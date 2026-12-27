(ns edgar.core
  (:require [hato.client :as hato]
            [jsonista.core :as json]
            [clojure.edn]
            [clojure.string])
  (:import [io.github.bucket4j Bandwidth Bucket]))

;;; ---------------------------------------------------------------------------
;;; Identity (SEC requires User-Agent: "Name email")
;;; ---------------------------------------------------------------------------

;; defonce here and for the state below: reloading this namespace must not
;; forget the identity, switch the disk cache off or empty the caches
(defonce ^{:dynamic true
           :doc "SEC-required User-Agent string. Set via set-identity! before making requests."}
  *identity*
  nil)

(defn set-identity!
  "Set the SEC Edgar identity used in all HTTP requests.
   Required by SEC fair-use policy.
   Example: (set-identity! \"Your Name your@email.com\")"
  [name-and-email]
  (alter-var-root #'*identity* (constantly name-and-email)))

(defn- identity-header []
  (when-not *identity*
    (throw (ex-info "Edgar identity not set. Call (e/init! \"Your Name your@email.com\") first."
                    {:type ::missing-identity})))
  {"User-Agent" *identity*
   "Accept" "application/json"})

;;; ---------------------------------------------------------------------------
;;; Rate limiter — SEC allows max 10 requests/second
;;;
;;; One token at a time, 9 per second: a bucket that holds more tokens lets a
;;; burst through on top of the refill (a capacity of 10 gave 19 requests in
;;; the first second), and at exactly 10 per second a late wake-up can put an
;;; eleventh request into the same second.
;;; ---------------------------------------------------------------------------

(defonce ^:private rate-limiter
  (delay
    (let [bandwidth (-> (Bandwidth/builder)
                        (.capacity 1)
                        (.refillGreedy 9 (java.time.Duration/ofSeconds 1))
                        .build)]
      (-> (Bucket/builder)
          (.addLimit bandwidth)
          .build))))

(defn- throttle! []
  (.consume (.asBlocking ^Bucket @rate-limiter) 1))

;;; ---------------------------------------------------------------------------
;;; HTTP client (hato, persistent connection pool)
;;; ---------------------------------------------------------------------------

(defonce ^:private http-client
  (delay (hato/build-http-client {:connect-timeout 10000
                                  :redirect-policy :always})))

(def ^:dynamic *read-timeout-ms*
  "Longest wait in milliseconds for the SEC to begin its answer (default 30 s).
   A request that exceeds it is retried like any other transport error."
  30000)

(def ^:dynamic *transfer-timeout-ms*
  "Longest time in milliseconds that one request may take in all, the body
   included (default 10 min). A request that exceeds it is not retried. Raise
   it when large files (the quarterly data sets of edgar.fsds are 50-130 MB)
   come in over a slow connection."
  600000)

;;; ---------------------------------------------------------------------------
;;; In-memory TTL cache
;;; ---------------------------------------------------------------------------

(defonce ^:private cache (atom {}))

(def ^:private eviction-interval
  "Number of cache-put! calls between full expired-entry sweeps.
   Between sweeps the O(n) scan is skipped to avoid a linear cost on every put
   in long-running processes. clear-cache! resets the counter to
   (dec eviction-interval) so the very next put after a clear always evicts."
  100)

(defonce ^{:private true
           :doc "Counts cache-put! calls mod eviction-interval.
   Initialised to (dec eviction-interval) so tests that call clear-cache!
   first will trigger an eviction sweep on their first subsequent put."}
  put-count
  (atom (dec eviction-interval)))

(def ^:private cache-ttl-metadata
  "TTL in milliseconds for metadata responses (submissions, tickers, search)."
  (* 5 60 1000))

(def ^:private cache-ttl-facts
  "TTL in milliseconds for heavy responses (company-facts, frames)."
  (* 60 60 1000))

(def ^:private cache-max-chars
  "Upper bound on the summed length of the responses in each in-memory cache,
   a sixteenth of the maximum heap. Parsed company facts take about 3.3 times
   the length of their JSON, so the JSON cache stays near a fifth of the heap;
   the number of entries alone does not bound it (256 large companies are
   over 4 GB)."
  (quot (.maxMemory (Runtime/getRuntime)) 16))

(defn- trim-cache
  "Drop entries of cache map m, lowest (order-key entry) first, until at most
   max-entries are left and their :size is at most cache-max-chars in all. The
   entry just put, newest-url, always stays."
  [m newest-url order-key max-entries]
  (let [size-of #(long (:size % 0))]
    (loop [m m
           size (transduce (map size-of) + 0 (vals m))
           candidates nil]
      (if (and (<= (count m) (long max-entries)) (<= (long size) (long cache-max-chars)))
        m
        (let [[[url entry] & more] (or candidates (sort-by (comp order-key val) (dissoc m newest-url)))]
          (if url
            (recur (dissoc m url) (- (long size) (long (size-of entry))) more)
            m))))))

(defn- cache-ttl-for [url]
  (if (re-find #"/api/xbrl/" url)
    cache-ttl-facts
    cache-ttl-metadata))

(defn- cache-get [url]
  (let [{:keys [value expires-at]} (get @cache url)]
    (when (and value (.isAfter ^java.time.Instant expires-at (java.time.Instant/now)))
      value)))

(defn- cache-evict!
  "Remove all expired entries from the cache. Called before each put to bound
   memory growth in long-running processes."
  []
  (let [now (java.time.Instant/now)]
    (swap! cache (fn [m]
                   (into {} (remove (fn [[_ v]]
                                      (.isAfter now ^java.time.Instant (:expires-at v)))
                                    m))))))

(def ^:private cache-max-entries
  "Upper bound on JSON cache entries, next to the bound on their size
   (cache-max-chars); the entries closest to expiry are dropped first."
  256)

(defn- cache-put!
  "size is the length of the response that value was parsed from."
  [url value size]
  (when (zero? (swap! put-count #(mod (inc %) eviction-interval)))
    (cache-evict!))
  (let [ttl (cache-ttl-for url)
        expires-at (.plusMillis (java.time.Instant/now) ttl)]
    (swap! cache
           (fn [m]
             (-> (assoc m url {:value value :expires-at expires-at :size size})
                 (trim-cache url :expires-at cache-max-entries))))))

;;; ---------------------------------------------------------------------------
;;; Bounded raw-response cache
;;;
;;; Raw (string) responses — filing HTML, filing indexes, .idx files — can be
;;; several MB each, so this cache holds fewer entries than the JSON cache,
;;; under the same bound on their size: when full, the oldest-inserted entries
;;; are evicted first.
;;; This makes repeated REPL calls like (e/text f) → (e/items f) → (e/tables f)
;;; hit the network once instead of re-downloading the document every time.
;;; ---------------------------------------------------------------------------

(def ^:private raw-cache-max-entries 64)

(def ^:private raw-cache-ttl
  "TTL in milliseconds for raw responses (filing documents are immutable
   once published, so a long TTL is safe)."
  (* 60 60 1000))

(defonce ^:private raw-cache (atom {}))

(defn- raw-cache-get [url]
  (let [{:keys [value expires-at]} (get @raw-cache url)]
    (when (and value (.isAfter ^java.time.Instant expires-at (java.time.Instant/now)))
      value)))

(defn- raw-cache-put! [url ^String value]
  (let [now (java.time.Instant/now)]
    (swap! raw-cache
           (fn [m]
             (let [live (into {} (remove (fn [[_ v]]
                                           (.isAfter now ^java.time.Instant (:expires-at v)))
                                         m))]
               (-> (assoc live url {:value value
                                    :expires-at (.plusMillis now raw-cache-ttl)
                                    :inserted-at now
                                    :size (count value)})
                   (trim-cache url :inserted-at raw-cache-max-entries)))))))

(defonce ^:private extra-cache-clearers (atom {}))

(defn register-cache-clearer!
  "Register (or replace) a named 0-arg fn that clear-cache! also runs.
   Lets higher-level namespaces hook their own caches into clear-cache!
   (e.g. edgar.company's ticker maps) without a circular dependency."
  [k f]
  (swap! extra-cache-clearers assoc k f))

(defn clear-cache!
  "Clear the in-memory HTTP response caches (JSON and raw), any registered
   derived caches (e.g. the ticker maps), and reset the eviction counter.
   After calling this, the next cache-put! will perform a full eviction
   sweep."
  []
  (reset! cache {})
  (reset! raw-cache {})
  (reset! put-count (dec eviction-interval))
  (doseq [[_ f] @extra-cache-clearers] (f))
  nil)

;;; ---------------------------------------------------------------------------
;;; Disk cache (opt-in, off by default)
;;;
;;; Persists HTTP response bodies across sessions as one pair of files per
;;; URL under a cache directory: <sha1>.edn (metadata: url, expiry) and
;;; <sha1>.dat (the body). No extra dependencies, transparent on disk,
;;; cleared with clear-disk-cache! or plain rm.
;;;
;;; TTLs are longer than the in-memory layer because the point is
;;; cross-session reuse: filing documents under /Archives/ are immutable
;;; once published (30-day default), JSON endpoints and the full-index /
;;; daily-index files (rewritten while their period is open) get 24 hours.
;;; ---------------------------------------------------------------------------

(defonce ^:private disk-cache-config (atom nil))

(def ^:private default-disk-cache-dir
  (str (System/getProperty "user.home") "/.edgarjure/http-cache"))

(defn- disk-cache-files
  "The cache entry files (<sha1>.edn / <sha1>.dat) in dir."
  [^java.io.File dir]
  (filter #(re-matches #"[0-9a-f]{40}\.(edn|dat)" (.getName ^java.io.File %))
          (or (.listFiles dir) [])))

(defn- sha1-hex [^String s]
  (let [d (.digest (java.security.MessageDigest/getInstance "SHA-1")
                   (.getBytes s "UTF-8"))]
    (apply str (map #(format "%02x" %) d))))

(defn enable-disk-cache!
  "Enable the persistent on-disk HTTP cache (off by default).
   Options:
     :dir             - cache directory (default ~/.edgarjure/http-cache)
     :ttl-json-ms     - TTL for JSON endpoints (submissions, companyfacts,
                        tickers, search) and for the full-index/daily-index
                        files, which change while their period is open
                        (default 24 h)
     :ttl-raw-ms      - TTL for raw filing documents: filing HTML/XML and
                        filing indexes (default 30 days; published filings
                        are immutable)
   Returns the config map in effect."
  [& {:keys [dir ttl-json-ms ttl-raw-ms]
      :or {ttl-json-ms (* 24 60 60 1000)
           ttl-raw-ms (* 30 24 60 60 1000)}}]
  (let [dir (java.io.File. (str (or dir default-disk-cache-dir)))]
    (.mkdirs dir)
    (reset! disk-cache-config {:dir dir
                               :ttl-json-ms ttl-json-ms
                               :ttl-raw-ms ttl-raw-ms})))

(defn disable-disk-cache!
  "Disable the on-disk HTTP cache (files are kept; delete with
   clear-disk-cache! first if desired)."
  []
  (reset! disk-cache-config nil))

(defn- disk-entry-files [url raw?]
  ;; raw? is part of the key: the same URL fetched raw and as JSON must not
  ;; share an entry (different TTLs, and a raw body handed to the JSON path
  ;; would fail to parse)
  (when-let [{:keys [dir]} @disk-cache-config]
    (let [h (sha1-hex (str url (when raw? "#raw")))]
      [(java.io.File. ^java.io.File dir (str h ".edn"))
       (java.io.File. ^java.io.File dir (str h ".dat"))])))

(defn- disk-cache-get
  "Return the cached body string for url, or nil. Deletes expired entries."
  [url raw?]
  (when-let [[meta-f data-f] (disk-entry-files url raw?)]
    (when (and (.isFile ^java.io.File meta-f) (.isFile ^java.io.File data-f))
      (let [{:keys [expires-at]} (clojure.edn/read-string (slurp meta-f))]
        (if (> (long expires-at) (System/currentTimeMillis))
          (slurp data-f)
          (do (.delete ^java.io.File meta-f)
              (.delete ^java.io.File data-f)
              nil))))))

(defn- index-url?
  "True for the EDGAR full-index and daily-index trees. Unlike filing
   documents these files are rewritten while their period is open (the
   current quarter's full-index files change daily; a quarter's daily-index
   listing grows every business day), so they must not get the long
   immutable-document TTL."
  [url]
  (boolean (re-find #"/Archives/edgar/(full-index|daily-index)/" (str url))))

(defn- disk-ttl-ms
  "Disk-cache TTL for url: raw filing documents under /Archives/ are
   immutable once published and get :ttl-raw-ms; JSON endpoints and the
   mutable full-index/daily-index files get the short :ttl-json-ms."
  [{:keys [ttl-json-ms ttl-raw-ms]} url raw?]
  (if (and raw? (not (index-url? url))) ttl-raw-ms ttl-json-ms))

(defn- disk-cache-put! [url raw? ^String body]
  (when-let [config @disk-cache-config]
    (when-let [[meta-f data-f] (disk-entry-files url raw?)]
      (let [ttl (disk-ttl-ms config url raw?)
            tmp (java.io.File/createTempFile "edgarjure" ".tmp"
                                             (.getParentFile ^java.io.File data-f))]
        (spit tmp body)
        ;; only write the metadata once the body is in place — and clean the
        ;; tmp file up on failure, since it matches no cache-maintenance filter
        (if (.renameTo tmp ^java.io.File data-f)
          (spit meta-f (pr-str {:url url
                                :raw? raw?
                                :expires-at (+ (System/currentTimeMillis) (long ttl))}))
          (.delete tmp))))))

(defn clear-disk-cache!
  "Delete every entry in the on-disk cache directory (whether or not the
   disk cache is currently enabled). Returns the number of entries removed."
  [& {:keys [dir]}]
  (let [files (disk-cache-files
               (java.io.File. (str (or dir (:dir @disk-cache-config) default-disk-cache-dir))))]
    (doseq [^java.io.File f files] (.delete f))
    (quot (count files) 2)))

(defn disk-cache-stats
  "Return {:dir path :entries n :bytes total} for the on-disk cache, or nil
   when disabled."
  []
  (when-let [{:keys [dir]} @disk-cache-config]
    (let [files (disk-cache-files dir)]
      {:dir (str dir)
       :entries (count (filter #(clojure.string/ends-with? (.getName ^java.io.File %) ".dat") files))
       :bytes (reduce + 0 (map #(.length ^java.io.File %) files))})))

;;; ---------------------------------------------------------------------------
;;; HTTP GET helpers (with exponential backoff retry)
;;; ---------------------------------------------------------------------------

(def ^:private max-retries 3)
(def ^:private retry-base-ms 2000)

(defn- retryable? [status]
  (or (= status 429) (>= status 500)))

(defn- get-within-deadline
  "hato GET on a thread of its own, so that a body that stops arriving cannot
   block the caller: the timeout of the JDK client ends with the headers.
   Returns the response, or ::transfer-timeout after *transfer-timeout-ms*."
  [url opts]
  (let [result (promise)
        opts (assoc opts :throw-exceptions? false :timeout *read-timeout-ms*)
        thread (Thread/startVirtualThread
                (bound-fn []
                  (deliver result (try (hato/get url opts) (catch Throwable t t)))))]
    (try
      (let [r (deref result *transfer-timeout-ms* ::transfer-timeout)]
        (if (instance? Throwable r) (throw r) r))
      ;; ends an abandoned transfer; no effect on one that is done
      (finally (.interrupt thread)))))

(defn- http-get-with-retry
  "Execute a hato GET with exponential backoff retry on 429/5xx and transport errors.
   Uses :throw-exceptions? false so all HTTP status codes are returned as response maps
   rather than thrown — enabling status-based retry logic to work correctly.
   Transport-level exceptions (no answer within *read-timeout-ms*, connection
   resets) are also retried; a transfer over *transfer-timeout-ms* is not, nor
   is one whose thread is interrupted (InterruptedException).
   Returns the response map on success.
   Throws ex-info ::http-error on exhausted retries or non-retryable 4xx."
  [url opts]
  (loop [attempt 0]
    (throttle!)
    (let [resp (try
                 (get-within-deadline url opts)
                 ;; the caller wants to stop, not to try again
                 (catch InterruptedException e (throw e))
                 (catch Exception e
                   (if (< attempt max-retries)
                     (do (Thread/sleep (long (* retry-base-ms (long (Math/pow 2 attempt)))))
                         ::transport-error)
                     (throw (ex-info (str "Transport error fetching " url)
                                     {:type ::http-error :url url}
                                     e)))))]
      (case resp
        ::transport-error (recur (inc attempt))
        ::transfer-timeout (throw (ex-info (str "Transfer not finished within " *transfer-timeout-ms*
                                                " ms (edgar.core/*transfer-timeout-ms*): " url)
                                           {:type ::http-error :url url}))
        (let [status (:status resp)]
          (cond
            (< status 400) resp
            (and (retryable? status) (< attempt max-retries))
            (do (Thread/sleep (long (* retry-base-ms (long (Math/pow 2 attempt)))))
                (recur (inc attempt)))
            :else
            (throw (ex-info (str "HTTP " status " from SEC API")
                            {:type ::http-error :status status :url url}))))))))

(defn edgar-get
  "Rate-limited GET against any SEC URL.
   Returns parsed JSON as a Clojure map, or raw body string if :raw? true.
   JSON responses are cached in memory (5 min for metadata, 1 hr for XBRL facts).
   Raw responses are cached in a bounded cache (64 entries, 1 hr TTL) so that
   repeated content access on the same filing does not re-download it.
   Both caches also stay within a share of the heap, so a run over many
   companies fetches the earlier ones again (use the disk cache there).
   When the opt-in disk cache is enabled (enable-disk-cache!), responses are
   also persisted across sessions and consulted between the memory caches
   and the network.
   Retries on 429/5xx with exponential backoff (up to 3 retries).
   Options:
     :raw?  - return body as string instead of parsing JSON (default false)
     :cache - which caches this request may read and write:
              :all  (default) in-memory and, when enabled, disk
              :disk skip the in-memory cache — for very large bodies such
                    as the 30-60 MB quarterly full-index files, which would
                    otherwise pin hundreds of MB in the entry-bounded cache
              :none no caching at all (always hits the network)"
  [url & {:keys [raw? cache] :or {raw? false cache :all}}]
  (let [mem? (= cache :all)
        disk? (not= cache :none)
        fetch (fn []
                (:body (http-get-with-retry url {:http-client @http-client
                                                 :headers (identity-header)
                                                 :as :string})))]
    (if raw?
      (or (when mem? (raw-cache-get url))
          (when-let [body (when disk? (disk-cache-get url true))]
            (when mem? (raw-cache-put! url body))
            body)
          (let [body (fetch)]
            (when mem? (raw-cache-put! url body))
            (when disk? (disk-cache-put! url true body))
            body))
      (or (when mem? (cache-get url))
          (when-let [body (when disk? (disk-cache-get url false))]
            (let [result (json/read-value body json/keyword-keys-object-mapper)]
              (when mem? (cache-put! url result (count body)))
              result))
          (let [body (fetch)
                result (json/read-value body json/keyword-keys-object-mapper)]
            (when mem? (cache-put! url result (count body)))
            (when disk? (disk-cache-put! url false body))
            result)))))

(defn edgar-get-bytes
  "Rate-limited GET returning raw bytes — for binary/archive downloads.
   Retries on 429/5xx with exponential backoff."
  [url]
  (:body (http-get-with-retry url {:http-client @http-client
                                   :headers (identity-header)
                                   :as :byte-array})))

;;; ---------------------------------------------------------------------------
;;; SEC base URLs
;;; ---------------------------------------------------------------------------

(def base-url "https://www.sec.gov")
(def data-url "https://data.sec.gov")
(def archives-url "https://www.sec.gov/Archives/edgar/data")
(def full-index-url "https://www.sec.gov/Archives/edgar/full-index")
(def daily-index-url "https://www.sec.gov/Archives/edgar/daily-index")
(def submissions-url (str data-url "/submissions"))
(def facts-url (str data-url "/api/xbrl/companyfacts"))
(def tickers-url (str base-url "/files/company_tickers.json"))
(def efts-url "https://efts.sec.gov/LATEST/search-index")

(defn pad-cik
  "Normalise a CIK (integer, or numeric string with or without leading
   zeros) to the 10-digit zero-padded string used in every returned map."
  [cik]
  (format "%010d" (Long/parseLong (clojure.string/trim (str cik)))))

(defn unpad-cik
  "A CIK without leading zeros, as used in Archives paths
   (\"0000320193\" → \"320193\")."
  [cik]
  (str (Long/parseLong (clojure.string/trim (str cik)))))

(defn dashed-accession
  "Normalise an accession number to dashed format XXXXXXXXXX-YY-ZZZZZZ;
   any other string is returned unchanged."
  [s]
  (if-let [[_ a b c] (re-matches #"(\d{10})-?(\d{2})-?(\d{6})" (str s))]
    (str a "-" b "-" c)
    s))

(defn archive-url
  "Archives URL of a filing's folder, or of doc-name inside it:
   https://www.sec.gov/Archives/edgar/data/{cik}/{accession-no-dashes}/{doc-name}"
  ([cik accession-number]
   (str archives-url "/" (unpad-cik cik) "/"
        (clojure.string/replace (str accession-number) "-" "") "/"))
  ([cik accession-number doc-name]
   (str (archive-url cik accession-number) doc-name)))

(defn url-encode
  "Percent-encode s for a URL query value (spaces as %20, not +)."
  ^String [s]
  (clojure.string/replace (java.net.URLEncoder/encode (str s) "UTF-8") "+" "%20"))

(defn cik-url [cik]
  (str submissions-url "/CIK" (pad-cik cik) ".json"))

(defn facts-endpoint [cik]
  (str facts-url "/CIK" (pad-cik cik) ".json"))
