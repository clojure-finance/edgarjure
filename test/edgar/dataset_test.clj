(ns edgar.dataset-test
  (:require [clojure.test :refer [deftest is testing]]
            [edgar.dataset :as dataset]
            [edgar.company :as company]
            [edgar.filings :as filings]
            [edgar.xbrl :as xbrl]
            [tech.v3.dataset :as ds]))

;;; ---------------------------------------------------------------------------
;;; multi-company-facts — guard against empty / failing tickers
;;; These tests stub out the HTTP layer by patching company/company-cik
;;; and xbrl/get-facts-dataset via with-redefs.
;;; ---------------------------------------------------------------------------

(deftest multi-company-facts-empty-tickers
  (testing "returns empty dataset for empty tickers vector"
    (let [result (dataset/multi-company-facts [])]
      (is (= 0 (ds/row-count result))))))

(deftest multi-company-facts-all-tickers-fail
  (testing "returns empty dataset when every ticker throws"
    (with-redefs [edgar.company/company-cik (fn [_] (throw (ex-info "not found" {})))]
      (let [result (binding [*err* (java.io.StringWriter.)]
                     (dataset/multi-company-facts ["BADINPUT" "ALSOBAD"]))]
        (is (= 0 (ds/row-count result)))
        (is (= ["BADINPUT" "ALSOBAD"] (map :ticker (:failed (meta result))))))))
  (testing "a missing identity is no failure of a ticker: it throws"
    (with-redefs [edgar.company/company-cik
                  (fn [_] (throw (ex-info "no identity" {:type :edgar.core/missing-identity})))]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"no identity"
                            (dataset/multi-company-facts ["AAPL"]))))))

(deftest multi-company-facts-partial-failure
  (testing "returns rows only for tickers that succeed; failed tickers are reported"
    (with-redefs [edgar.company/company-cik (fn [t] t)
                  edgar.xbrl/get-facts-dataset
                  (fn [cik & _]
                    (if (= cik "GOOD")
                      (ds/->dataset [{:taxonomy "us-gaap" :concept "Assets"
                                      :unit "USD" :end "2023-12-31"
                                      :val 1000 :accn "0001-23-000001"
                                      :fy 2023 :fp "FY" :form "10-K"
                                      :filed "2024-01-15" :frame "CY2023Q4I"
                                      :label "Assets" :description "Total assets"}])
                      (throw (ex-info "HTTP 404 from SEC API"
                                      {:type :edgar.core/http-error :status 404}))))]
      (doseq [as-of [nil "2024-06-30"]]
        (let [err (java.io.StringWriter.)
              result (binding [*err* err]
                       (dataset/multi-company-facts ["GOOD" "BAD"] :as-of as-of))]
          (is (= 1 (ds/row-count result)))
          (is (= ["GOOD"] (vec (get result :ticker))))
          (is (= [{:ticker "BAD" :type :edgar.core/http-error :status 404
                   :message "HTTP 404 from SEC API"}]
                 (:failed (meta result))))
          (is (re-find #"1 of 2 companies left out of the panel: BAD \(HTTP 404" (str err)))))
      (testing "nothing to report when every ticker succeeds"
        (let [err (java.io.StringWriter.)
              result (binding [*err* err] (dataset/multi-company-facts ["GOOD"]))]
          (is (nil? (:failed (meta result))))
          (is (= "" (str err))))))))

(deftest multi-company-facts-period-test
  (testing ":start-date and :end-date reach the facts of every company"
    (let [seen (atom [])]
      (with-redefs [edgar.company/company-cik (fn [t] t)
                    edgar.xbrl/get-facts-dataset
                    (fn [cik & {:as opts}]
                      (swap! seen conj [cik (select-keys opts [:start-date :end-date])])
                      (ds/->dataset [{:concept "Assets" :unit "USD" :end "2023-12-31" :val 1
                                      :form "10-K" :filed "2024-01-15"}]))]
        (dataset/multi-company-facts ["A" "B"] :start-date "2020-01-01" :end-date "2023-12-31")
        (is (= [["A" {:start-date "2020-01-01" :end-date "2023-12-31"}]
                ["B" {:start-date "2020-01-01" :end-date "2023-12-31"}]]
               @seen))))))

(deftest multi-company-facts-as-of-dedup-test
  (let [restated [{:taxonomy "us-gaap" :concept "Assets" :unit "USD"
                   :start nil :end "2023-12-31" :val 900 :accn "0001-23-000001"
                   :fy 2023 :fp "FY" :form "10-K"
                   :filed "2023-11-01" :frame nil
                   :label "Assets" :description ""}
                  {:taxonomy "us-gaap" :concept "Assets" :unit "USD"
                   :start nil :end "2023-12-31" :val 1000 :accn "0001-24-000001"
                   :fy 2023 :fp "FY" :form "10-K"
                   :filed "2024-01-15" :frame nil
                   :label "Assets" :description ""}]]
    (with-redefs [edgar.company/company-cik (fn [t] t)
                  edgar.xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset restated))]
      (testing "as-of before the second filing: only the first survives the filter"
        (let [result (dataset/multi-company-facts ["AAPL"] :concept "Assets" :as-of "2023-12-31")]
          (is (= 1 (ds/row-count result)))
          (is (= [900] (vec (ds/column result :val))))))
      (testing "as-of after both filings: dedup keeps the most recently filed"
        (let [result (dataset/multi-company-facts ["AAPL"] :concept "Assets" :as-of "2024-12-31")]
          (is (= 1 (ds/row-count result)))
          (is (= [1000] (vec (ds/column result :val))))))
      (testing "dedup is per ticker: the same fact under two tickers is kept twice"
        (let [result (dataset/multi-company-facts ["AAPL" "MSFT"] :concept "Assets"
                                                  :as-of "2024-12-31")]
          (is (= 2 (ds/row-count result)))
          (is (= #{"AAPL" "MSFT"} (set (ds/column result :ticker))))))))
  (testing "as-of nil returns all rows unfiltered"
    (with-redefs [edgar.company/company-cik (fn [t] t)
                  edgar.xbrl/get-facts-dataset
                  (fn [_ & _]
                    (ds/->dataset
                     [{:taxonomy "us-gaap" :concept "Assets" :unit "USD"
                       :start nil :end "2022-12-31" :val 800 :accn "0001-22-000001"
                       :fy 2022 :fp "FY" :form "10-K"
                       :filed "2022-11-01" :frame nil
                       :label "Assets" :description ""}
                      {:taxonomy "us-gaap" :concept "Assets" :unit "USD"
                       :start nil :end "2023-12-31" :val 1000 :accn "0001-23-000001"
                       :fy 2023 :fp "FY" :form "10-K"
                       :filed "2023-11-01" :frame nil
                       :label "Assets" :description ""}]))]
      (let [result (dataset/multi-company-facts ["AAPL"] :concept "Assets")]
        (is (= 2 (ds/row-count result))))))
  (testing "distinct duration windows (same concept+end, different :start) are preserved"
    (with-redefs [edgar.company/company-cik (fn [t] t)
                  edgar.xbrl/get-facts-dataset
                  (fn [_ & _]
                    (ds/->dataset
                     [{:taxonomy "us-gaap" :concept "Revenue" :unit "USD"
                       :start "2023-07-01" :end "2023-09-30" :val 300 :accn "0001-23-000001"
                       :fy 2023 :fp "Q3" :form "10-Q"
                       :filed "2023-11-01" :frame nil
                       :label "Revenue" :description ""}
                      {:taxonomy "us-gaap" :concept "Revenue" :unit "USD"
                       :start "2023-01-01" :end "2023-09-30" :val 900 :accn "0001-23-000001"
                       :fy 2023 :fp "Q3" :form "10-Q"
                       :filed "2023-11-01" :frame nil
                       :label "Revenue" :description ""}]))]
      (let [result (dataset/multi-company-facts ["AAPL"] :concept "Revenue" :form "10-Q" :as-of "2024-01-01")]
        (is (= 2 (ds/row-count result)) "3-month and 9-month windows must not be collapsed")))))

(deftest pivot-wide-test
  (let [f dataset/pivot-wide
        rows [{:end "2023-09-30" :concept "Assets" :val 100 :frame nil :start nil}
              {:end "2023-09-30" :concept "Liabilities" :val 50 :frame nil :start nil}
              {:end "2022-09-30" :concept "Assets" :val 90 :frame nil :start nil}]
        ds-in (ds/->dataset rows)
        result (f ds-in)]
    (testing "returns a dataset"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset result)))
    (testing "one row per :end period"
      (is (= 2 (ds/row-count result))))
    (testing "concept names become columns"
      (let [cols (set (map name (ds/column-names result)))]
        (is (contains? cols "end"))
        (is (contains? cols "Assets"))
        (is (contains? cols "Liabilities"))))
    (testing "nil-valued columns (frame, start) do not cause missing-key errors"
      (is (= 2 (ds/row-count result))))
    (testing "rows sorted by :end descending"
      (is (= ["2023-09-30" "2022-09-30"] (mapv str (ds/column result :end)))))
    (testing "empty input returns an empty dataset"
      (is (= 0 (ds/row-count (f (ds/->dataset []))))))))

(defn- cell [result end col & [ticker]]
  (get (first (filter #(and (= end (str (:end %)))
                            (or (nil? ticker) (= ticker (:ticker %))))
                      (ds/rows result {:nil-missing? true})))
       col))

(deftest pivot-wide-duration-preference-test
  ;; regression (AAPL live): a 10-K's facts carry the fiscal-year figure and
  ;; quarterly-footnote figures sharing its end date; the old first-row pick
  ;; returned the Q4 value for FY2018 Net Income
  (let [rows [{:concept "NetIncomeLoss" :unit "USD" :start "2018-07-01" :end "2018-09-29"
               :val 14125.0 :filed "2018-11-05"}
              {:concept "NetIncomeLoss" :unit "USD" :start "2017-10-01" :end "2018-09-29"
               :val 59531.0 :filed "2018-11-05"}
              ;; the same fiscal year restated in a later 10-K
              {:concept "NetIncomeLoss" :unit "USD" :start "2017-10-01" :end "2018-09-29"
               :val 59500.0 :filed "2020-10-30"}]
        result (dataset/pivot-wide (ds/->dataset rows))]
    (testing "the longest window wins, and among equal windows the latest filing"
      (is (= 1 (ds/row-count result)))
      (is (= 59500.0 (cell result "2018-09-29" "NetIncomeLoss"))))
    (testing "row order does not matter"
      (is (= 59500.0 (cell (dataset/pivot-wide (ds/->dataset (reverse rows)))
                           "2018-09-29" "NetIncomeLoss"))))))

(deftest pivot-wide-panel-and-units-test
  (testing "panel input keys rows by [ticker end]: no company is dropped"
    ;; regression (live): (e/pivot (e/panel ["AMZN" "JPM"] :concept "Assets"))
    ;; dropped JPM because both firms share December fiscal-year ends
    (let [rows [{:ticker "AMZN" :concept "Assets" :unit "USD" :start nil
                 :end "2024-12-31" :val 624.9 :filed "2025-02-07"}
                {:ticker "JPM" :concept "Assets" :unit "USD" :start nil
                 :end "2024-12-31" :val 4002.8 :filed "2025-02-14"}]
          result (dataset/pivot-wide (ds/->dataset rows))]
      (is (= 2 (ds/row-count result)))
      (is (= ["AMZN" "JPM"] (vec (ds/column result :ticker))))
      (is (= 624.9 (cell result "2024-12-31" "Assets" "AMZN")))
      (is (= 4002.8 (cell result "2024-12-31" "Assets" "JPM")))))
  (testing "a concept reported in several units gets one column per unit"
    (let [rows [{:concept "Revenues" :unit "USD" :start "2023-01-01" :end "2023-12-31"
                 :val 100.0 :filed "2024-02-01"}
                {:concept "Revenues" :unit "EUR" :start "2023-01-01" :end "2023-12-31"
                 :val 92.0 :filed "2024-02-01"}
                {:concept "Assets" :unit "USD" :start nil :end "2023-12-31"
                 :val 500.0 :filed "2024-02-01"}]
          result (dataset/pivot-wide (ds/->dataset rows))]
      (is (= 100.0 (cell result "2023-12-31" "Revenues (USD)")))
      (is (= 92.0 (cell result "2023-12-31" "Revenues (EUR)")))
      (is (= 500.0 (cell result "2023-12-31" "Assets")) "single-unit concepts keep plain names")
      (is (not (contains? (set (ds/column-names result)) "Revenues"))))))

(deftest multi-company-facts-empty-with-as-of-test
  (testing "empty ticker list with :as-of returns an empty dataset instead of throwing"
    (let [result (dataset/multi-company-facts [] :as-of "2024-01-01")]
      (is (= 0 (ds/row-count result)))))
  (testing "all-failing tickers with :as-of also return empty"
    (with-redefs [edgar.company/company-cik (fn [_] (throw (ex-info "not found" {})))]
      (let [result (dataset/multi-company-facts ["BAD"] :as-of "2024-01-01")]
        (is (= 0 (ds/row-count result)))))))

(deftest pivot-wide-10k-footnote-windows-test
  ;; regression (live): (e/pivot (e/panel ["AAPL"] :concept "NetIncomeLoss"))
  ;; kept the 10-K's quarter-end footnote rows, e.g. 2018-06-30 11.5B,
  ;; interleaved with the fiscal-year rows
  (let [rows [{:ticker "AAPL" :concept "NetIncomeLoss" :unit "USD" :form "10-K"
               :start "2017-10-01" :end "2018-09-29" :val 59531.0 :filed "2018-11-05"}
              {:ticker "AAPL" :concept "NetIncomeLoss" :unit "USD" :form "10-K"
               :start "2018-07-01" :end "2018-09-29" :val 14125.0 :filed "2018-11-05"}
              {:ticker "AAPL" :concept "NetIncomeLoss" :unit "USD" :form "10-K"
               :start "2018-04-01" :end "2018-06-30" :val 11519.0 :filed "2018-11-05"}
              {:ticker "AAPL" :concept "Assets" :unit "USD" :form "10-K"
               :start nil :end "2018-09-29" :val 365725.0 :filed "2018-11-05"}]
        result (dataset/pivot-wide (ds/->dataset rows))]
    (testing "only the fiscal-year end survives"
      (is (= ["2018-09-29"] (mapv str (ds/column result :end))))
      (is (= 59531.0 (cell result "2018-09-29" "NetIncomeLoss")))
      (is (= 365725.0 (cell result "2018-09-29" "Assets"))))
    (testing ":ticker and :end lead, concepts follow alphabetically"
      (is (= [:ticker :end "Assets" "NetIncomeLoss"] (vec (ds/column-names result))))))
  (testing "10-Q facts keep their 3-month windows"
    (let [rows [{:concept "Revenues" :unit "USD" :form "10-Q" :start "2024-01-01"
                 :end "2024-03-31" :val 5.0 :filed "2024-05-01"}]]
      (is (= 5.0 (cell (dataset/pivot-wide (ds/->dataset rows)) "2024-03-31" "Revenues"))))))

(deftest multi-company-facts-amendments-test
  (testing "a panel as of a day after a 10-K/A has the restated value"
    (with-redefs [company/company-cik (fn [t] t)
                  xbrl/get-facts-dataset
                  (fn [& _]
                    (ds/->dataset
                     (for [[v filed form] [[1.0 "2009-10-27" "10-K"] [2.0 "2010-01-25" "10-K/A"]
                                           [3.0 "2010-01-26" "10-Q"]]]
                       {:concept "Assets" :unit "USD" :start nil :end "2009-09-26"
                        :val v :form form :filed filed})))]
      (let [vals-of #(vec (:val (apply dataset/multi-company-facts ["X"] %&)))]
        (is (= [1.0] (vals-of :as-of "2010-01-24")))
        (is (= [2.0] (vals-of :as-of "2010-02-01")))
        (is (= [1.0 2.0] (vals-of)))
        (is (= [3.0] (vals-of :form "10-Q")))))))

;;; ---------------------------------------------------------------------------
;;; filings->dataset, get-filings-dataset
;;; ---------------------------------------------------------------------------

(def ^:private two-filings
  [{:cik "0000320193" :form "10-K" :filingDate "2025-10-31" :accessionNumber "0000320193-25-000079"
    :primaryDocument "aapl-20250927.htm" :primaryDocDescription "10-K" :reportDate "2025-09-27"
    :isInlineXBRL 1 :size 9000000 :items ""}
   {:cik "0000320193" :form "8-K" :filingDate "2025-10-30" :accessionNumber "0000320193-25-000077"
    :primaryDocument "aapl-20251030.htm" :primaryDocDescription "8-K" :reportDate "2025-10-30"
    :isInlineXBRL 1 :size 400000 :items "2.02,9.01"}])

(deftest filings->dataset-test
  (testing "one row per filing, the columns of a filing list"
    (let [d (dataset/filings->dataset two-filings)]
      (is (= "filings" (ds/dataset-name d)))
      (is (= 2 (ds/row-count d)))
      (is (= #{:cik :form :filingDate :accessionNumber :primaryDocument :primaryDocDescription
               :reportDate :isInlineXBRL}
             (set (ds/column-names d))))
      (is (= ["10-K" "8-K"] (vec (:form d))))
      (is (= ["0000320193-25-000079" "0000320193-25-000077"] (vec (:accessionNumber d))))))
  (testing "a name, and a key that some filings lack"
    (let [d (dataset/filings->dataset (update two-filings 1 dissoc :reportDate) :name "mine")]
      (is (= "mine" (ds/dataset-name d)))
      (is (= ["2025-09-27" nil] (vec (:reportDate d))))))
  (testing "no filings"
    (is (zero? (ds/row-count (dataset/filings->dataset []))))))

(deftest get-filings-dataset-test
  (let [seen (atom nil)]
    (with-redefs [filings/get-filings (fn [& args] (reset! seen args) two-filings)]
      (let [d (dataset/get-filings-dataset "AAPL" :form "10-K" :limit 2)]
        (is (= ["AAPL" :form "10-K" :limit 2] @seen) "the options go to get-filings")
        (is (= "AAPL filings" (ds/dataset-name d)))
        (is (= ["2025-10-31" "2025-10-30"] (vec (:filingDate d))))))))
