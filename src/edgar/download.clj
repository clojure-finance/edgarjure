(ns edgar.download
  (:require [edgar.core :as core]
            [edgar.filings :as filings]
            [edgar.filing :as filing]
            [edgar.schema :as schema]
            [babashka.fs :as fs]))

;;; ---------------------------------------------------------------------------
;;; Result envelope helpers
;;; ---------------------------------------------------------------------------

(defn- ok [path] {:status :ok :path path})
(defn- err [accession type msg] {:status :error :accession-number accession :type type :message msg})

;;; ---------------------------------------------------------------------------
;;; Single-company bulk downloader (sec-edgar-downloader analog)
;;; ---------------------------------------------------------------------------

(defn- output-path
  "Return the output file path for a filing's primary document — the same
   path filing/filing-save! writes to."
  [f dir]
  (when-let [primary (filing/primary-doc (filing/filing-index f))]
    (str (fs/path (filing/save-dir f dir) (:name primary)))))

(defn- all-output-paths
  "Return the output file paths of every document filing-save-all! would
   write for a filing, or nil when its index lists none."
  [f dir]
  (let [out-dir (filing/save-dir f dir)]
    (->> (:files (filing/filing-index f))
         (keep :name)
         distinct
         (map #(str (fs/path out-dir %)))
         seq)))

(defn- fully-downloaded?
  "True when every file a download of this filing would write already
   exists — all documents with :download-all?, else the primary document."
  [f dir download-all?]
  (boolean
   (if download-all?
     (when-let [paths (all-output-paths f dir)]
       (every? #(fs/exists? (fs/path %)) paths))
     (when-let [p (output-path f dir)] (fs/exists? (fs/path p))))))

(defn download-filings!
  "Download filings for a ticker or CIK to a local directory.
   Options:
     :form            - form type e.g. \"10-K\" (nil: every form type)
     :limit           - max number of filings (default all)
     :start-date      - \"YYYY-MM-DD\"
     :end-date        - \"YYYY-MM-DD\"
     :download-all?   - download all attachments, not just primary doc (default false)
     :skip-existing?  - skip filings already fully on disk: the primary
                        document exists, or with :download-all? every
                        document in the filing's index (default false)
   Returns a seq of result maps per filing:
     {:status :ok    :path  \"...\"}              ; primary-doc-only download
     {:status :ok    :paths [\"...\" \"...\"]}     ; download-all? download
     {:status :skipped :accession-number \"...\"}
     {:status :error   :accession-number \"...\" :type ... :message \"...\"}"
  [ticker-or-cik dir & {:keys [form limit start-date end-date download-all? skip-existing?]
                        :or {download-all? false skip-existing? false} :as opts}]
  (schema/validate! schema/DownloadArgs (or opts {}))
  (try
    ;; realised up front: a failing submissions-chunk fetch then yields one
    ;; error envelope before any download, never midway through the results
    (let [fs-list (doall (filings/get-filings ticker-or-cik
                                              :form form
                                              :start-date start-date
                                              :end-date end-date
                                              :limit limit))]
      (doall
       (for [f fs-list]
         (try
           (if (and skip-existing? (fully-downloaded? f dir download-all?))
             {:status :skipped :accession-number (:accessionNumber f)}
             (if download-all?
               {:status :ok :paths (filing/filing-save-all! f dir)}
               (let [path (filing/filing-save! f dir)]
                 (if path
                   (ok path)
                   {:status :skipped
                    :accession-number (:accessionNumber f)
                    :reason :no-primary-doc}))))
           (catch Exception e
             (let [data (ex-data e)
                   type (or (:type data) :exception)]
               (err (:accessionNumber f) type (.getMessage e))))))))
    ;; the filings list itself failed (unknown ticker, submissions fetch):
    ;; return one error envelope instead of letting the exception escape —
    ;; in download-batch! it would otherwise abort every remaining ticker
    (catch Exception e
      (let [data (ex-data e)
            type (or (:type data) :exception)]
        [(err nil type (.getMessage e))]))))

;;; ---------------------------------------------------------------------------
;;; Batch downloader — multiple tickers (secedgar analog)
;;; ---------------------------------------------------------------------------

(defn- run-bounded
  "(f x) for each x of xs on at most n threads at a time, as a vector in the
   order of xs. A thread takes the next x as soon as it is done with one. The
   calls see the dynamic bindings of the caller. When a call throws, or the
   caller is interrupted, the calls still running are interrupted and the
   exception is thrown here."
  [n f xs]
  (let [xs (vec xs)
        pool (java.util.concurrent.Executors/newFixedThreadPool (max 1 (min (long n) (count xs))))
        call (bound-fn* f)]
    (try
      (let [tasks (mapv (fn [x] (.submit pool ^Callable (fn [] (call x)))) xs)]
        (mapv (fn [^java.util.concurrent.Future task]
                (try
                  (.get task)
                  (catch java.util.concurrent.ExecutionException e
                    (throw (or (.getCause e) e)))))
              tasks))
      (finally
        (.shutdownNow pool)))))

(defn download-batch!
  "Download filings for a seq of tickers/CIKs to a directory.
   Options same as download-filings! plus:
     :parallelism - number of tickers whose filings are downloaded at the same
                    time (default 4). The requests of all of them together
                    stay within the SEC's rate limit.
   Returns a map of {ticker -> [result-maps]}"
  [tickers dir & {:keys [form limit start-date end-date parallelism download-all? skip-existing?]
                  :or {parallelism 4 download-all? false skip-existing? false} :as opts}]
  (schema/validate! schema/DownloadBatchArgs (or opts {}))
  (let [download-one (fn [ticker]
                       [ticker
                        (download-filings! ticker dir
                                           :form form
                                           :limit limit
                                           :start-date start-date
                                           :end-date end-date
                                           :download-all? download-all?
                                           :skip-existing? skip-existing?)])]
    (into {} (run-bounded parallelism download-one tickers))))

;;; ---------------------------------------------------------------------------
;;; Index downloader — download raw quarterly full-index files
;;; ---------------------------------------------------------------------------

(defn download-index!
  "Download all quarterly index files for a year range to a directory.
   Returns a seq of result maps {:status :ok :path ...} or {:status :error ...}.
   type: \"company\" | \"form\" | \"master\" (default \"company\")
   Files (30-60 MB each) are written as fetched bytes and never enter the
   in-memory or disk HTTP caches."
  [start-year end-year dir & {:keys [type quarters]
                              :or {type "company" quarters [1 2 3 4]} :as opts}]
  (schema/validate! schema/DownloadIndexArgs (or opts {}))
  (doall
   (for [year (range start-year (inc end-year))
         q quarters
         :let [url (filings/full-index-url year q type)
               out-dir (fs/path dir (str year) (str "QTR" q))
               out-file (fs/path out-dir (str type ".idx"))]]
     (try
       (fs/create-dirs out-dir)
       (fs/write-bytes out-file (core/edgar-get-bytes url))
       (ok (str out-file))
       (catch Exception e
         (err (str year "/QTR" q) :exception (.getMessage e)))))))
