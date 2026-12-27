(ns edgar.download-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [babashka.fs :as fs]
            [edgar.download :as download]
            [edgar.core :as core]
            [edgar.filing :as filing]
            [edgar.filings :as filings]))

;;; ---------------------------------------------------------------------------
;;; Result envelope shape — the core of issue 6
;;; ---------------------------------------------------------------------------

(def ^:private mock-filing
  {:cik "0000320193"
   :accessionNumber "0000320193-24-000001"
   :form "10-K"
   :primaryDocument "report.htm"})

(deftest download-filings-primary-doc-shape-test
  (testing "primary-doc download returns a single map with :path, not a vector"
    (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               filing/filing-save! (fn [_ _] "/data/10-K/320193/acc/report.htm")]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))]
      (is (= 1 (count result)) "one result per filing")
      (let [r (first result)]
        (is (map? r) "result is a map, not a vector")
        (is (= :ok (:status r)))
        (is (= "/data/10-K/320193/acc/report.htm" (:path r)))
        (is (not (contains? r :paths)) ":path key used for primary-doc download"))))

  (testing "download-all? returns a single map with :paths (vector), not a vector of maps"
    (let [saved ["/data/10-K/320193/acc/report.htm"
                 "/data/10-K/320193/acc/ex21.htm"]
          result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               filing/filing-save-all! (fn [_ _] saved)]
                   (download/download-filings! "AAPL" "/data" :form "10-K" :download-all? true))]
      (is (= 1 (count result)) "one result per filing even with download-all?")
      (let [r (first result)]
        (is (map? r) "result is a map, not a vector of maps")
        (is (= :ok (:status r)))
        (is (= saved (:paths r)) ":paths key holds the list of saved file paths")
        (is (not (contains? r :path)) ":path key not used for download-all? download"))))

  (testing "every result is a plain map regardless of download-all? flag"
    (let [result-single (with-redefs [filings/get-filings (fn [& _] [mock-filing mock-filing])
                                      filing/filing-save! (fn [_ _] "/a/file.htm")]
                          (download/download-filings! "AAPL" "/data" :form "10-K"))
          result-all (with-redefs [filings/get-filings (fn [& _] [mock-filing mock-filing])
                                   filing/filing-save-all! (fn [_ _] ["/a/1.htm" "/a/2.htm"])]
                       (download/download-filings! "AAPL" "/data" :form "10-K" :download-all? true))]
      (is (every? map? result-single) "all results are maps (primary-doc mode)")
      (is (every? map? result-all) "all results are maps (download-all? mode)"))))

(deftest download-filings-skipped-shape-test
  (testing "skipped filing returns {:status :skipped :accession-number ...}"
    (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               edgar.filing/filing-index
                               (fn [_] {:files [{:sequence "1" :name "report.htm"
                                                 :type "10-K" :description "Annual Report"
                                                 :size "100"}]
                                        :formType "10-K"})
                               edgar.filing/primary-doc
                               (fn [_] {:sequence "1" :name "report.htm"})
                               fs/exists? (fn [_] true)]
                   (download/download-filings! "AAPL" "/data"
                                               :form "10-K"
                                               :skip-existing? true))]
      (is (= 1 (count result)))
      (let [r (first result)]
        (is (= :skipped (:status r)))
        (is (= "0000320193-24-000001" (:accession-number r)))))))

(deftest download-filings-skip-existing-all-test
  ;; regression: with :download-all? the skip check looked only at the
  ;; primary document, so a resumed bulk download skipped filings whose
  ;; exhibits were still missing
  (let [idx {:files [{:sequence "1" :name "report.htm" :type "10-K"}
                     {:sequence "2" :name "ex21.htm" :type "EX-21"}]}]
    (testing "download-all?: a filing with a missing exhibit is re-downloaded"
      (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                                 filing/filing-index (fn [_] idx)
                                 fs/exists? (fn [p] (str/ends-with? (str p) "report.htm"))
                                 filing/filing-save-all!
                                 (fn [_ _] ["/d/report.htm" "/d/ex21.htm"])]
                     (download/download-filings! "AAPL" "/data" :form "10-K"
                                                 :download-all? true
                                                 :skip-existing? true))]
        (is (= :ok (:status (first result))))
        (is (= ["/d/report.htm" "/d/ex21.htm"] (:paths (first result))))))
    (testing "download-all?: skipped only when every document exists"
      (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                                 filing/filing-index (fn [_] idx)
                                 fs/exists? (fn [_] true)]
                     (download/download-filings! "AAPL" "/data" :form "10-K"
                                                 :download-all? true
                                                 :skip-existing? true))]
        (is (= :skipped (:status (first result))))
        (is (= "0000320193-24-000001" (:accession-number (first result))))))))

(deftest download-filings-error-shape-test
  (testing "exception during download produces {:status :error ...} envelope"
    (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               filing/filing-save!
                               (fn [_ _] (throw (ex-info "HTTP 404"
                                                         {:type ::core/http-error
                                                          :status 404})))]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))]
      (is (= 1 (count result)))
      (let [r (first result)]
        (is (= :error (:status r)))
        (is (= "0000320193-24-000001" (:accession-number r)))
        (is (= "HTTP 404" (:message r)))))))

(deftest download-filings-list-failure-test
  (testing "a failure while listing (e.g. an older submissions chunk) downloads nothing"
    (let [saved (atom 0)
          result (with-redefs [filings/get-filings
                               (fn [& _] (cons mock-filing
                                               (lazy-seq (throw (ex-info "HTTP 503 from SEC API"
                                                                         {:type ::core/http-error :status 503})))))
                               filing/filing-save! (fn [_ _] (swap! saved inc) "/data/x.htm")]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))]
      (is (zero? @saved))
      (is (= [{:status :error :accession-number nil :type ::core/http-error
               :message "HTTP 503 from SEC API"}]
             result)))))

(deftest download-filings-multi-filing-shape-test
  (testing "multiple filings all return plain maps"
    (let [filings-seq [mock-filing
                       (assoc mock-filing :accessionNumber "0000320193-24-000002")]
          paths ["/data/10-K/320193/acc1/report.htm"
                 "/data/10-K/320193/acc2/report.htm"]
          call-count (atom 0)
          result (with-redefs [filings/get-filings (fn [& _] filings-seq)
                               filing/filing-save!
                               (fn [_ _]
                                 (nth paths (min @call-count (dec (count paths)))
                                      (do (swap! call-count inc) nil)))]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))]
      (is (= 2 (count result)))
      (is (every? map? result))
      (is (every? #(= :ok (:status %)) result)))))

(deftest download-filings-nil-primary-doc-test
  (testing "filing with no primary document yields :skipped, not {:status :ok :path nil}"
    (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               filing/filing-save! (fn [_ _] nil)]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))]
      (is (= 1 (count result)))
      (let [r (first result)]
        (is (= :skipped (:status r)))
        (is (= "0000320193-24-000001" (:accession-number r)))
        (is (= :no-primary-doc (:reason r)))
        (is (not (contains? r :path)) "no :path key on a skipped result"))))
  (testing "nil path does not produce {:status :ok :path nil}"
    (let [result (with-redefs [filings/get-filings (fn [& _] [mock-filing])
                               filing/filing-save! (fn [_ _] nil)]
                   (download/download-filings! "AAPL" "/data" :form "10-K"))
          r (first result)]
      (is (not= :ok (:status r))))))

(deftest download-batch-unknown-ticker-isolation-test
  (testing "an unresolvable ticker yields one error envelope and the batch continues"
    (with-redefs [filings/get-filings
                  (fn [t & _]
                    (if (= t "BAD")
                      (throw (ex-info "Unknown ticker" {:type :edgar.company/unknown-ticker}))
                      [mock-filing]))
                  filing/filing-save! (fn [_ _] "/data/10-K/file.htm")]
      (let [result (download/download-batch! ["BAD" "GOOD"] "/data" :form "10-K")]
        (is (= #{"BAD" "GOOD"} (set (keys result))) "every ticker gets a result")
        (let [bad (first (get result "BAD"))]
          (is (= :error (:status bad)))
          (is (= :edgar.company/unknown-ticker (:type bad))))
        (is (= :ok (:status (first (get result "GOOD"))))
            "the healthy ticker is unaffected")))))

;;; ---------------------------------------------------------------------------
;;; download-batch! parallelism
;;; ---------------------------------------------------------------------------

(deftest download-batch-parallelism-test
  (testing "as many tickers at a time as :parallelism says, also beyond the number of processors"
    (let [n 48
          all-running (java.util.concurrent.CountDownLatch. n)
          result (with-redefs [download/download-filings!
                               (fn [ticker & _]
                                 (.countDown all-running)
                                 ;; false when the others never start
                                 [{:status (if (.await all-running 10 java.util.concurrent.TimeUnit/SECONDS) :ok :error)
                                   :path ticker}])]
                   (download/download-batch! (map #(str "T" %) (range n)) "/data" :parallelism n))]
      (is (= n (count result)))
      (is (every? #(= [{:status :ok :path (key %)}] (val %)) result))))
  (testing "never more than :parallelism, and a slow ticker does not hold up the ones after it"
    (let [running (atom 0)
          most (atom 0)
          last-started (java.util.concurrent.CountDownLatch. 1)
          result (with-redefs [download/download-filings!
                               (fn [ticker & _]
                                 (swap! most max (swap! running inc))
                                 (let [status (cond
                                                (= "LAST" ticker) (do (.countDown last-started) :ok)
                                                ;; waits until the last ticker has started
                                                (= "SLOW" ticker) (if (.await last-started 10 java.util.concurrent.TimeUnit/SECONDS) :ok :error)
                                                :else (do (Thread/sleep 5) :ok))]
                                   (swap! running dec)
                                   [{:status status :path ticker}]))]
                   (download/download-batch! ["SLOW" "A" "B" "C" "D" "E" "LAST"] "/data" :parallelism 2))]
      (is (= 2 @most))
      (is (= #{"SLOW" "A" "B" "C" "D" "E" "LAST"} (set (keys result))))
      (is (every? #(= :ok (:status (first (val %)))) result))))
  (testing "no tickers"
    (is (= {} (download/download-batch! [] "/data"))))
  (testing "the calls see the dynamic bindings of the caller"
    (binding [core/*read-timeout-ms* 1234]
      (is (= {"A" [1234]}
             (with-redefs [download/download-filings! (fn [& _] [core/*read-timeout-ms*])]
               (download/download-batch! ["A"] "/data")))))))

;;; ---------------------------------------------------------------------------
;;; download-index!
;;; ---------------------------------------------------------------------------

(deftest download-index-test
  (let [dir (fs/create-temp-dir)]
    (try
      (testing "one file per year and quarter, the bytes as fetched"
        (let [urls (atom [])
              result (with-redefs [core/edgar-get-bytes (fn [url]
                                                          (swap! urls conj url)
                                                          (.getBytes (str "index of " url) "UTF-8"))]
                       (download/download-index! 2023 2024 (str dir) :type "master" :quarters [1 4]))
              path (fn [year q] (str (fs/path dir (str year) (str "QTR" q) "master.idx")))]
          (is (= ["https://www.sec.gov/Archives/edgar/full-index/2023/QTR1/master.idx"
                  "https://www.sec.gov/Archives/edgar/full-index/2023/QTR4/master.idx"
                  "https://www.sec.gov/Archives/edgar/full-index/2024/QTR1/master.idx"
                  "https://www.sec.gov/Archives/edgar/full-index/2024/QTR4/master.idx"]
                 @urls))
          (is (= [{:status :ok :path (path 2023 1)} {:status :ok :path (path 2023 4)}
                  {:status :ok :path (path 2024 1)} {:status :ok :path (path 2024 4)}]
                 result))
          (is (= "index of https://www.sec.gov/Archives/edgar/full-index/2024/QTR4/master.idx"
                 (slurp (path 2024 4))))))
      (testing "company.idx and all four quarters by default"
        (let [urls (atom [])]
          (with-redefs [core/edgar-get-bytes (fn [url] (swap! urls conj url) (byte-array 0))]
            (download/download-index! 2020 2020 (str dir)))
          (is (= (mapv #(str "https://www.sec.gov/Archives/edgar/full-index/2020/QTR" % "/company.idx") [1 2 3 4])
                 @urls))))
      (testing "a quarter that fails gets an error, the others are still written"
        (let [result (with-redefs [core/edgar-get-bytes
                                   (fn [url]
                                     (if (str/includes? url "QTR2")
                                       (throw (ex-info "HTTP 403 from SEC API" {:status 403}))
                                       (.getBytes "x" "UTF-8")))]
                       (download/download-index! 2019 2019 (str dir) :type "form" :quarters [1 2 3]))]
          (is (= [:ok :error :ok] (mapv :status result)))
          (is (= {:status :error :accession-number "2019/QTR2" :type :exception
                  :message "HTTP 403 from SEC API"}
                 (second result)))
          (is (fs/exists? (fs/path dir "2019" "QTR3" "form.idx")))
          (is (not (fs/exists? (fs/path dir "2019" "QTR2" "form.idx"))))))
      (finally (fs/delete-tree dir)))))
