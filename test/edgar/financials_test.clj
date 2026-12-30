(ns edgar.financials-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.company :as company]
            [edgar.financials :as fin]
            [edgar.fsds :as fsds]
            [edgar.reclass :as reclass]
            [edgar.util :as util]
            [edgar.xbrl :as xbrl]
            [tech.v3.dataset :as ds])
  (:import [java.time LocalDate]))

;;; ---------------------------------------------------------------------------
;;; instant? / duration?
;;; ---------------------------------------------------------------------------

(deftest instant-test
  (let [instant? #'edgar.financials/instant?]
    (testing "row without :start is instant (balance sheet)"
      (is (instant? {:end "2023-09-30" :val 100})))
    (testing "row with :start is not instant (duration)"
      (is (not (instant? {:start "2023-07-01" :end "2023-09-30" :val 100}))))
    (testing "row with nil :start is instant"
      (is (instant? {:start nil :end "2023-09-30" :val 100})))))

(deftest duration-test
  (let [duration? #'edgar.financials/duration?]
    (testing "row with :start is duration (income/cashflow)"
      (is (duration? {:start "2023-07-01" :end "2023-09-30" :val 100})))
    (testing "row without :start is not duration"
      (is (not (duration? {:end "2023-09-30" :val 100}))))
    (testing "row with nil :start is not duration"
      (is (not (duration? {:start nil :end "2023-09-30" :val 100}))))))

;;; ---------------------------------------------------------------------------
;;; resolve-fallback
;;; ---------------------------------------------------------------------------

(deftest resolve-fallback-test
  (let [f #'edgar.financials/resolve-fallback]
    (testing "returns [label [winner]] when only first candidate is available"
      (is (= ["Revenue" ["Revenues"]]
             (f ["Revenue" "Revenues" "SalesRevenueNet"]
                #{"Revenues"}))))
    (testing "returns all present candidates when multiple match"
      (is (= ["Revenue" ["Revenues" "SalesRevenueNet"]]
             (f ["Revenue" "Revenues" "SalesRevenueNet"]
                #{"Revenues" "SalesRevenueNet"}))))
    (testing "returns nil when no candidate is available"
      (is (nil? (f ["Revenue" "Revenues" "SalesRevenueNet"] #{}))))
    (testing "returns nil when available set is empty"
      (is (nil? (f ["Revenue" "Revenues"] #{}))))))

;;; ---------------------------------------------------------------------------
;;; resolve-all-chains
;;; ---------------------------------------------------------------------------

(deftest resolve-all-chains-test
  (let [f #'edgar.financials/resolve-all-chains
        chains [["Revenue" "Revenues" "SalesRevenueNet"]
                ["Net Income" "NetIncomeLoss" "ProfitLoss"]
                ["Missing" "ConceptNotPresent"]]]
    (testing "resolved chains include all present candidates"
      (let [result (f chains #{"Revenues" "SalesRevenueNet" "NetIncomeLoss"})]
        (is (= 2 (count result)))
        (is (some #(= ["Revenue" ["Revenues" "SalesRevenueNet"]] %) result))
        (is (some #(= ["Net Income" ["NetIncomeLoss"]] %) result))))
    (testing "chain with no available concepts is omitted"
      (let [result (f chains #{"Revenues" "NetIncomeLoss"})]
        (is (every? #(not= "Missing" (first %)) result))))
    (testing "concept->label map derived from result covers all candidates"
      (let [result (f chains #{"Revenues" "SalesRevenueNet" "NetIncomeLoss"})
            concept->label (into {} (mapcat (fn [[label winners]]
                                              (map (fn [w] [w label]) winners))
                                            result))]
        (is (= "Revenue" (get concept->label "Revenues")))
        (is (= "Revenue" (get concept->label "SalesRevenueNet")))
        (is (= "Net Income" (get concept->label "NetIncomeLoss")))))))

;;; ---------------------------------------------------------------------------
;;; dedup-restatements
;;; ---------------------------------------------------------------------------

(deftest dedup-restatements-test
  (let [f #'edgar.financials/dedup-restatements]
    (testing "keeps most-recently-filed row per [concept unit start end]"
      (let [rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 100}
                  {:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2024-01-15" :val 105}
                  {:concept "Assets" :unit "USD" :start nil :end "2022-09-30" :filed "2022-10-28" :val 90}]
            result (vec (f rows))]
        (is (= 2 (count result)))
        (is (some #(= 105 (:val %)) result))
        (is (some #(= 90 (:val %)) result))
        (is (not (some #(= 100 (:val %)) result)))))
    (testing "distinct duration windows preserved — same concept+end, different :start"
      (let [rows [{:concept "Revenue" :unit "USD" :start "2023-07-01" :end "2023-09-30" :filed "2023-11-03" :val 300}
                  {:concept "Revenue" :unit "USD" :start "2023-01-01" :end "2023-09-30" :filed "2023-11-03" :val 900}]
            result (vec (f rows))]
        (is (= 2 (count result)) "3-month and 9-month windows must not be collapsed")))
    (testing "no duplicates → same count"
      (let [unique-rows [{:concept "A" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 1}
                         {:concept "B" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 2}]
            result (vec (f unique-rows))]
        (is (= 2 (count result)))))))

(deftest dedup-restatements-returns-flat-seq-test
  ;; Regression clarity test for Issue #11:
  ;; The old code used (mapcat (fn [[_ g]] [(reduce ...)]) ...) — wrapping
  ;; the reduce result in a vector purely to unwrap it via mapcat.
  ;; Fixed to (map (fn [[_ g]] (reduce ...)) ...) — same result, clearer intent.
  ;; This test explicitly verifies the output is a flat seq of maps, not a
  ;; seq of single-element vectors.
  (let [f #'edgar.financials/dedup-restatements
        rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30"
               :filed "2023-11-03" :val 100}
              {:concept "Assets" :unit "USD" :start nil :end "2023-09-30"
               :filed "2024-01-15" :val 105}
              {:concept "Liabilities" :unit "USD" :start nil :end "2023-09-30"
               :filed "2023-11-03" :val 50}]
        result (vec (f rows))]
    (testing "result is a seq of plain maps, not a seq of vectors"
      (is (every? map? result)
          "each element must be a plain map, not a single-element vector"))
    (testing "count is one per unique [concept unit start end] group"
      (is (= 2 (count result))))
    (testing "values are accessible directly as map keys (not via first)"
      (let [assets-row (first (filter #(= "Assets" (:concept %)) result))]
        (is (= 105 (:val assets-row))
            "latest-filed value must be accessible directly via :val")))))

(deftest dedup-by-priority-test
  (let [f #'edgar.financials/dedup-by-priority
        concept->label {"CashAndCashEquivalentsAtCarryingValue" "Cash and Equivalents"
                        "CashCashEquivalentsAndShortTermInvestments" "Cash and Equivalents"
                        "LongTermDebt" "Long-Term Debt"
                        "LongTermDebtNoncurrent" "Long-Term Debt"}
        concept->priority {"CashAndCashEquivalentsAtCarryingValue" 0
                           "CashCashEquivalentsAndShortTermInvestments" 1
                           "LongTermDebt" 0
                           "LongTermDebtNoncurrent" 1}]
    (testing "keeps highest-priority concept when both co-exist for same period"
      (let [rows [{:concept "CashAndCashEquivalentsAtCarryingValue"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 100}
                  {:concept "CashCashEquivalentsAndShortTermInvestments"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 300}]
            result (vec (f rows concept->label concept->priority))]
        (is (= 1 (count result)))
        (is (= "CashAndCashEquivalentsAtCarryingValue" (:concept (first result))))
        (is (= 100 (:val (first result))))))
    (testing "different line items are not collapsed"
      (let [rows [{:concept "CashAndCashEquivalentsAtCarryingValue"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 100}
                  {:concept "LongTermDebt"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 500}]
            result (vec (f rows concept->label concept->priority))]
        (is (= 2 (count result)))))
    (testing "single-concept groups pass through unchanged"
      (let [rows [{:concept "CashAndCashEquivalentsAtCarryingValue"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 100}]
            result (vec (f rows concept->label concept->priority))]
        (is (= 1 (count result)))
        (is (= 100 (:val (first result))))))
    (testing "different periods for same chain are kept separately"
      (let [rows [{:concept "CashAndCashEquivalentsAtCarryingValue"
                   :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :val 100}
                  {:concept "CashCashEquivalentsAndShortTermInvestments"
                   :unit "USD" :start nil :end "2022-12-31" :filed "2023-02-01" :val 250}]
            result (vec (f rows concept->label concept->priority))]
        (is (= 2 (count result)) "different periods must both survive")))))

;;; ---------------------------------------------------------------------------
;;; dedup-point-in-time
;;; ---------------------------------------------------------------------------

(deftest dedup-point-in-time-test
  (let [f #'edgar.financials/dedup-point-in-time]
    (testing "as-of nil behaves like dedup-restatements (latest filed wins)"
      (let [rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 100}
                  {:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2024-01-15" :val 105}
                  {:concept "Assets" :unit "USD" :start nil :end "2022-09-30" :filed "2022-10-28" :val 90}]
            result (vec (f rows nil))]
        (is (= 2 (count result)))
        (is (some #(= 105 (:val %)) result))))
    (testing "as-of before the restatement excludes the restatement"
      (let [rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 100}
                  {:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2024-01-15" :val 105}
                  {:concept "Assets" :unit "USD" :start nil :end "2022-09-30" :filed "2022-10-28" :val 90}]
            result (vec (f rows "2023-12-31"))]
        (is (= 2 (count result)))
        (is (some #(= 100 (:val %)) result))
        (is (not (some #(= 105 (:val %)) result)))))
    (testing "as-of before all rows returns empty"
      (let [rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30" :filed "2023-11-03" :val 100}]
            result (vec (f rows "2022-01-01"))]
        (is (empty? result))))
    (testing "distinct duration windows preserved under point-in-time"
      (let [rows [{:concept "Revenue" :unit "USD" :start "2023-07-01" :end "2023-09-30" :filed "2023-11-03" :val 300}
                  {:concept "Revenue" :unit "USD" :start "2023-01-01" :end "2023-09-30" :filed "2023-11-03" :val 900}]
            result (vec (f rows "2024-01-01"))]
        (is (= 2 (count result)) "3-month and 9-month windows must not be collapsed")))))

(deftest dedup-point-in-time-returns-flat-seq-test
  ;; Same class of fix as dedup-restatements — verifies flat seq output.
  (let [f #'edgar.financials/dedup-point-in-time
        rows [{:concept "Assets" :unit "USD" :start nil :end "2023-09-30"
               :filed "2023-11-03" :val 100}
              {:concept "Assets" :unit "USD" :start nil :end "2023-09-30"
               :filed "2024-01-15" :val 105}
              {:concept "Liabilities" :unit "USD" :start nil :end "2023-09-30"
               :filed "2023-11-03" :val 50}]
        result (vec (f rows nil))]
    (testing "result (as-of nil path) is a seq of plain maps"
      (is (every? map? result)))
    (testing "count is one per group"
      (is (= 2 (count result))))
    (testing "values accessible directly"
      (is (= 105 (:val (first (filter #(= "Assets" (:concept %)) result))))))
    (testing "result (as-of path) is also a seq of plain maps"
      (let [result (vec (f rows "2023-12-31"))]
        (is (every? map? result))
        (is (= 2 (count result)))
        (is (= 100 (:val (first (filter #(= "Assets" (:concept %)) result)))))))))

;;; ---------------------------------------------------------------------------
;;; to-wide
;;; ---------------------------------------------------------------------------

(deftest to-wide-test
  (let [f #'edgar.financials/to-wide
        rows [{:end "2023-09-30" :line-item "Revenue" :val 100}
              {:end "2023-09-30" :line-item "Net Income" :val 20}
              {:end "2022-09-30" :line-item "Revenue" :val 90}
              {:end "2022-09-30" :line-item "Net Income" :val 15}]
        long-ds (ds/->dataset rows)]
    (testing "returns a dataset"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset (f long-ds))))
    (testing "one row per period"
      (is (= 2 (ds/row-count (f long-ds)))))
    (testing "columns include :end plus one per line-item"
      (let [cols (set (map name (ds/column-names (f long-ds))))]
        (is (contains? cols "end"))
        (is (contains? cols "Revenue"))
        (is (contains? cols "Net Income"))))
    (testing "empty dataset returns empty dataset"
      (is (= 0 (ds/row-count (f (ds/->dataset []))))))))

(deftest to-wide-nil-columns-test
  (let [f #'edgar.financials/to-wide
        rows [{:end "2023-09-30" :line-item "Total Assets" :val 100 :start nil :frame nil}
              {:end "2023-09-30" :line-item "Current Assets" :val 40 :start nil :frame nil}
              {:end "2022-09-30" :line-item "Total Assets" :val 90 :start nil :frame nil}]
        long-ds (ds/->dataset rows)]
    (testing "nil-valued columns do not cause missing-key errors"
      (is (= 2 (ds/row-count (f long-ds)))))
    (testing "line-item columns are present when nil columns exist"
      (let [cols (set (map name (ds/column-names (f long-ds))))]
        (is (contains? cols "Total Assets"))
        (is (contains? cols "Current Assets"))))))

(deftest to-wide-quarterly-columns-test
  (let [f #'edgar.financials/to-wide
        ;; Simulate 10-Q long output: two periods, two line items, with :val-q and :val-ltm
        rows [{:end "2024-03-31" :line-item "Revenue" :val 210 :val-q 110 :val-ltm 460}
              {:end "2024-03-31" :line-item "Net Income" :val 42 :val-q 22 :val-ltm 90}
              {:end "2023-12-31" :line-item "Revenue" :val 100 :val-q 100 :val-ltm nil}
              {:end "2023-12-31" :line-item "Net Income" :val 20 :val-q 20 :val-ltm nil}]
        long-ds (ds/->dataset rows)
        result (f long-ds)
        col-names (set (map name (ds/column-names result)))]
    (testing "one row per period"
      (is (= 2 (ds/row-count result))))
    (testing "plain :val columns present"
      (is (contains? col-names "Revenue"))
      (is (contains? col-names "Net Income")))
    (testing ":val-q columns present as \"<line-item> (Q)\""
      (is (contains? col-names "Revenue (Q)"))
      (is (contains? col-names "Net Income (Q)")))
    (testing ":val-ltm columns present as \"<line-item> (LTM)\""
      (is (contains? col-names "Revenue (LTM)"))
      (is (contains? col-names "Net Income (LTM)")))
    (testing "correct values in wide rows"
      (let [rows-out (->> (ds/rows result {:nil-missing? true})
                          (sort-by :end #(compare %2 %1))
                          vec)
            latest (first rows-out)]
        (is (= 210 (get latest "Revenue")))
        (is (= 110 (get latest "Revenue (Q)")))
        (is (= 460 (get latest "Revenue (LTM)")))))))

(deftest to-wide-mixed-units-test
  ;; regression: the pivot grouped on [end line-item] only, so a line item
  ;; reported in two currencies collapsed into one cell — EUR supplied the
  ;; plain value and USD the (Q) value of the same column, unlabeled
  (let [f #'edgar.financials/to-wide
        rows [{:end "2024-03-31" :line-item "Revenue" :unit "USD" :val 100
               :val-q 100 :val-ltm nil}
              {:end "2024-03-31" :line-item "Revenue" :unit "EUR" :val 90
               :val-q 90 :val-ltm nil}
              {:end "2024-03-31" :line-item "Net Income" :unit "USD" :val 10
               :val-q 10 :val-ltm nil}]
        result (f (ds/->dataset rows))
        col-names (set (map name (ds/column-names result)))
        row (first (ds/rows result {:nil-missing? true}))]
    (testing "a multi-unit line item gets one column per unit"
      (is (contains? col-names "Revenue"))
      (is (contains? col-names "Revenue (EUR)"))
      (is (not (contains? col-names "Revenue (USD)"))
          "the unit with the most values in the statement keeps the plain label"))
    (testing "values and (Q) derivations stay within their unit"
      (is (= 100 (get row "Revenue")))
      (is (= 100 (get row "Revenue (Q)")))
      (is (= 90 (get row "Revenue (EUR)")))
      (is (= 90 (get row "Revenue (EUR) (Q)"))))
    (testing "a single-unit line item keeps its plain label"
      (is (= 10 (get row "Net Income"))))))

(deftest to-wide-no-quarterly-columns-test
  (let [f #'edgar.financials/to-wide
        ;; 10-K long output: no :val-q or :val-ltm columns
        rows [{:end "2024-09-30" :line-item "Revenue" :val 400}
              {:end "2024-09-30" :line-item "Net Income" :val 100}
              {:end "2023-09-30" :line-item "Revenue" :val 350}
              {:end "2023-09-30" :line-item "Net Income" :val 90}]
        long-ds (ds/->dataset rows)
        result (f long-ds)
        col-names (set (map name (ds/column-names result)))]
    (testing "no spurious (Q) or (LTM) columns when source has none"
      (is (not (some #(str/ends-with? % " (Q)") col-names)))
      (is (not (some #(str/ends-with? % " (LTM)") col-names))))
    (testing "plain columns still present"
      (is (contains? col-names "Revenue"))
      (is (contains? col-names "Net Income")))))

(deftest concepts-in-data-test
  (let [f #'edgar.financials/concepts-in-data]
    (testing "returns set of concept strings"
      (let [ds (ds/->dataset [{:concept "Assets" :val 1}
                              {:concept "Assets" :val 2}
                              {:concept "Liabilities" :val 3}])]
        (is (= #{"Assets" "Liabilities"} (f ds)))))
    (testing "returns empty set for empty dataset"
      (is (= #{} (f (ds/->dataset [])))))))

(deftest filter-by-duration-type-test
  (let [f #'edgar.financials/filter-by-duration-type
        instant-row {:end "2023-09-30" :val 100}
        duration-row {:start "2023-07-01" :end "2023-09-30" :val 200}
        rows [instant-row duration-row]]
    (testing ":instant keeps only rows without :start"
      (is (= [instant-row] (vec (f rows :instant)))))
    (testing ":duration keeps only rows with :start"
      (is (= [duration-row] (vec (f rows :duration)))))
    (testing ":any keeps all rows"
      (is (= rows (vec (f rows :any)))))))

(deftest as-reported-statement-test
  (let [f #'edgar.financials/as-reported-statement
        facts-ds (ds/->dataset [{:concept "Assets" :form "10-K" :val 100 :start nil}
                                {:concept "Liabilities" :form "10-K" :val 50 :start nil}
                                {:concept "Revenue" :form "10-K" :val 200 :start nil}
                                {:concept "Assets" :form "10-Q" :val 90 :start nil}])
        concepts [["Total Assets" "Assets"] ["Total Liabilities" "Liabilities"]]]
    (testing "filters to matching concepts and form"
      (let [result (f facts-ds concepts "10-K" :any)]
        (is (= 2 (ds/row-count result)))
        (is (every? #{"Assets" "Liabilities"} (ds/column result :concept)))))
    (testing "excludes non-matching form"
      (let [result (f facts-ds concepts "10-K" :any)]
        (is (every? #{"10-K"} (ds/column result :form)))))
    (testing "does not map labels or add :line-item / :method"
      (let [result (f facts-ds concepts "10-K" :any)
            cols (set (ds/column-names result))]
        (is (not (contains? cols :line-item)))
        (is (not (contains? cols :method)))))
    (testing "does NOT deduplicate restatements — all filed rows survive"
      (let [dup-ds (ds/->dataset [{:concept "Assets" :form "10-K" :val 100 :start nil
                                   :unit "USD" :end "2023-09-30" :filed "2023-11-01"}
                                  {:concept "Assets" :form "10-K" :val 105 :start nil
                                   :unit "USD" :end "2023-09-30" :filed "2024-11-01"}])
            result (f dup-ds concepts "10-K" :instant)]
        (is (= 2 (ds/row-count result))
            "as-reported view keeps both the original and the restated row")))
    (testing "returns empty dataset when no concepts match"
      (is (= 0 (ds/row-count (f facts-ds [["X" "NonExistentConcept"]] "10-K" :any)))))))

(deftest normalized-statement-multi-candidate-test
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset
                  [{:concept "SalesRevenueNet" :form "10-K" :val 100
                    :unit "USD" :start "2015-01-01" :end "2015-12-31"
                    :filed "2016-02-01" :frame nil}
                   {:concept "Revenues" :form "10-K" :val 200
                    :unit "USD" :start "2020-01-01" :end "2020-12-31"
                    :filed "2021-02-01" :frame nil}])
        chains [["Revenue" "Revenues" "SalesRevenueNet" "SalesRevenueGoodsNet"]]]
    (testing "both present candidates are included — no historical periods dropped"
      (let [result (f facts-ds chains "10-K" :duration nil nil)]
        (is (= 2 (ds/row-count result)) "pre-2018 SalesRevenueNet and post-2018 Revenues must both appear")))
    (testing "both rows carry the same :line-item label"
      (let [result (f facts-ds chains "10-K" :duration nil nil)
            labels (set (ds/column result :line-item))]
        (is (= #{"Revenue"} labels))))))

(deftest normalized-statement-empty-concepts-test
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset [{:concept "Assets" :form "10-K" :val 100
                                 :end "2023-09-30" :filed "2023-11-01" :start nil}])
        chains [["Missing" "ConceptNotInData"]]]
    (testing "returns empty dataset when no chains resolve"
      (let [result (f facts-ds chains "10-K" :instant nil nil)]
        (is (= 0 (ds/row-count result)))))))

(deftest normalized-statement-sort-order-test
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset
                  [{:concept "Assets" :form "10-K" :val 100
                    :end "2022-09-30" :filed "2022-10-28" :start nil :frame nil}
                   {:concept "Assets" :form "10-K" :val 200
                    :end "2023-09-30" :filed "2023-11-03" :start nil :frame nil}
                   {:concept "LiabilitiesCurrent" :form "10-K" :val 50
                    :end "2022-09-30" :filed "2022-10-28" :start nil :frame nil}
                   {:concept "LiabilitiesCurrent" :form "10-K" :val 80
                    :end "2023-09-30" :filed "2023-11-03" :start nil :frame nil}])
        chains [["Total Assets" "Assets"]
                ["Current Liabilities" "LiabilitiesCurrent"]]
        result (f facts-ds chains "10-K" :instant nil nil)
        ends (vec (ds/column result :end))]
    (testing "most recent period comes first (:end descending)"
      (is (= "2023-09-30" (first ends)))
      (is (every? #(>= (compare (first ends) %) 0) ends)))
    (testing ":line-item sorted ascending within each period"
      (let [period-2023 (->> (ds/rows result {:nil-missing? true})
                             (filter #(= "2023-09-30" (:end %)))
                             (map :line-item))]
        (is (= (sort period-2023) period-2023))))))

(deftest normalized-statement-overlapping-concepts-test
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset
                  [{:concept "CashAndCashEquivalentsAtCarryingValue" :form "10-K" :val 100
                    :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :frame nil}
                   {:concept "CashCashEquivalentsAndShortTermInvestments" :form "10-K" :val 300
                    :unit "USD" :start nil :end "2023-12-31" :filed "2024-02-01" :frame nil}
                   {:concept "CashAndCashEquivalentsAtCarryingValue" :form "10-K" :val 90
                    :unit "USD" :start nil :end "2022-12-31" :filed "2023-02-01" :frame nil}
                   {:concept "CashCashEquivalentsAndShortTermInvestments" :form "10-K" :val 270
                    :unit "USD" :start nil :end "2022-12-31" :filed "2023-02-01" :frame nil}])
        chains [["Cash and Equivalents"
                 "CashAndCashEquivalentsAtCarryingValue"
                 "CashCashEquivalentsAndShortTermInvestments"]]]
    (testing "only the primary (index 0) concept survives when both are present"
      (let [result (f facts-ds chains "10-K" :instant nil nil)]
        (is (= 2 (ds/row-count result)) "one row per period, not two")
        (is (= #{100 90} (set (ds/column result :val)))
            "values come from CashAndCashEquivalentsAtCarryingValue only")
        (is (= #{"Cash and Equivalents"} (set (ds/column result :line-item))))))
    (testing "works with :as-of too"
      (let [result (f facts-ds chains "10-K" :instant "2023-06-01" nil)]
        (is (= 1 (ds/row-count result)) "only 2022 period visible before as-of")
        (is (= 90 (first (ds/column result :val))))))))

;;; ---------------------------------------------------------------------------
;;; Quarterly and LTM derivation — date-window based
;;; The SEC :fy/:fp fields describe the filing, not the observation period,
;;; so the derivation works purely from :start/:end dates.
;;; ---------------------------------------------------------------------------

(deftest duration-months-test
  (let [f #'edgar.financials/duration-months]
    (testing "classifies calendar quarters"
      (is (= 3 (f {:start "2023-01-01" :end "2023-03-31"}))))
    (testing "classifies 13-week fiscal quarters (e.g. Apple)"
      (is (= 3 (f {:start "2025-09-28" :end "2025-12-27"}))))
    (testing "classifies 6/9/12-month YTD windows"
      (is (= 6 (f {:start "2023-01-01" :end "2023-06-30"})))
      (is (= 9 (f {:start "2023-01-01" :end "2023-09-30"})))
      (is (= 12 (f {:start "2023-01-01" :end "2023-12-31"})))
      (is (= 12 (f {:start "2024-09-29" :end "2025-09-27"})) "52-week fiscal year"))
    (testing "nil for instant rows"
      (is (nil? (f {:end "2023-03-31"})))
      (is (nil? (f {:start nil :end "2023-03-31"}))))
    (testing "nil for windows that are not whole quarters"
      (is (nil? (f {:start "2023-01-01" :end "2023-01-31"}))))))

(deftest add-quarterly-and-ltm-test
  (let [f #'edgar.financials/add-quarterly-and-ltm]
    (testing "10-K data is returned unchanged — no :val-q or :val-ltm columns"
      (let [ds (ds/->dataset [{:line-item "Revenue" :val 400
                               :unit "USD" :start "2023-10-01" :end "2024-09-30"}])
            result (f ds "10-K" nil)]
        (is (= ds result))
        (is (not (some #{:val-q} (ds/column-names result))))))
    (testing "10-Q data gets :duration-months, :val-q and :val-ltm columns"
      (let [ds (ds/->dataset
                [{:line-item "Revenue" :val 100 :unit "USD" :concept "Revenues"
                  :start "2024-01-01" :end "2024-03-31"}
                 {:line-item "Revenue" :val 210 :unit "USD" :concept "Revenues"
                  :start "2024-01-01" :end "2024-06-30"}])
            result (f ds "10-Q" nil)
            rows (->> (ds/rows result {:nil-missing? true}) (sort-by :end) vec)]
        (is (some #{:duration-months} (ds/column-names result)))
        (is (some #{:val-q} (ds/column-names result)))
        (is (some #{:val-ltm} (ds/column-names result)))
        (is (= 100 (:val-q (first rows))) "3-month row: val-q = val")
        (is (= 110 (:val-q (second rows))) "6-month YTD row: val-q = 210 - 100")))
    (testing "empty dataset returns empty dataset"
      (let [result (f (ds/->dataset []) "10-Q" nil)]
        (is (= 0 (ds/row-count result)))))))

(deftest val-q-comparative-period-safety-test
  ;; Regression test for the fy/fp collision bug: a Q2 10-Q carries current
  ;; 3-month, current YTD, AND prior-year comparative rows, all sharing the
  ;; same :fy/:fp. The old fy/fp-keyed derivation mixed the windows and
  ;; produced garbage (negative revenue). Date-window keying must not.
  (let [f #'edgar.financials/add-quarterly-and-ltm
        rows [;; current-year Q1
              {:line-item "Revenue" :val 190 :unit "USD"
               :start "2023-10-01" :end "2023-12-31" :fy 2024 :fp "Q1"}
              ;; current 3-month Q2
              {:line-item "Revenue" :val 210 :unit "USD"
               :start "2024-01-01" :end "2024-03-31" :fy 2024 :fp "Q2"}
              ;; current 6-month YTD — same fy/fp as the 3-month row
              {:line-item "Revenue" :val 400 :unit "USD"
               :start "2023-10-01" :end "2024-03-31" :fy 2024 :fp "Q2"}
              ;; prior-year comparative 3-month — ALSO fy 2024 fp Q2
              {:line-item "Revenue" :val 110 :unit "USD"
               :start "2023-01-01" :end "2023-03-31" :fy 2024 :fp "Q2"}
              ;; prior-year comparative 6-month — ALSO fy 2024 fp Q2
              {:line-item "Revenue" :val 210 :unit "USD"
               :start "2022-10-01" :end "2023-03-31" :fy 2024 :fp "Q2"}
              ;; prior-year Q1 (from last year's Q1 filing)
              {:line-item "Revenue" :val 100 :unit "USD"
               :start "2022-10-01" :end "2022-12-31" :fy 2023 :fp "Q1"}]
        result (f (ds/->dataset rows) "10-Q" nil)
        by-window (into {} (map (fn [r] [[(str (:start r)) (str (:end r))] (:val-q r)])
                                (ds/rows result {:nil-missing? true})))]
    (testing "current 3-month row keeps its own value"
      (is (= 210 (get by-window ["2024-01-01" "2024-03-31"]))))
    (testing "current YTD row derives the same quarter via differencing"
      (is (= 210 (get by-window ["2023-10-01" "2024-03-31"]))
          "400 YTD - 190 Q1 = 210, not corrupted by comparative rows"))
    (testing "comparative 3-month row keeps its own (prior-year) value"
      (is (= 110 (get by-window ["2023-01-01" "2023-03-31"]))))
    (testing "comparative YTD row derives prior-year quarter correctly"
      (is (= 110 (get by-window ["2022-10-01" "2023-03-31"]))
          "210 prior YTD - 100 prior Q1 = 110"))
    (testing "no negative quarterly revenue anywhere (the old failure mode)"
      (is (every? #(or (nil? %) (pos? %)) (vals by-window))))))

(deftest normalized-statement-quarterly-test
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset
                  [{:concept "Revenues" :form "10-Q" :val 100
                    :unit "USD" :start "2023-10-01" :end "2023-12-31"
                    :filed "2024-02-01" :fy 2024 :fp "Q1" :frame nil}
                   {:concept "Revenues" :form "10-Q" :val 210
                    :unit "USD" :start "2023-10-01" :end "2024-03-31"
                    :filed "2024-05-01" :fy 2024 :fp "Q2" :frame nil}
                   {:concept "Revenues" :form "10-Q" :val 330
                    :unit "USD" :start "2023-10-01" :end "2024-06-30"
                    :filed "2024-08-01" :fy 2024 :fp "Q3" :frame nil}])
        chains [["Revenue" "Revenues"]]]
    (testing "10-Q normalized statement includes :val-q column"
      (let [result (f facts-ds chains "10-Q" :duration nil nil)
            rows (->> (ds/rows result {:nil-missing? true})
                      (sort-by :end)
                      vec)]
        (is (some #{:val-q} (ds/column-names result)))
        (is (= 100 (:val-q (nth rows 0))) "Q1 val-q = reported (3-month window)")
        (is (= 110 (:val-q (nth rows 1))) "Q2 val-q = 210 - 100 (YTD differencing)")
        (is (= 120 (:val-q (nth rows 2))) "Q3 val-q = 330 - 210")))
    (testing "10-K normalized statement does NOT include :val-q"
      (let [facts-10k (ds/->dataset
                       [{:concept "Revenues" :form "10-K" :val 400
                         :unit "USD" :start "2023-10-01" :end "2024-09-30"
                         :filed "2024-11-01" :fy 2024 :fp "FY" :frame nil}])
            result (f facts-10k chains "10-K" :duration nil nil)]
        (is (not (some #{:val-q} (ds/column-names result))))))))

(deftest normalized-statement-ltm-test
  ;; LTM requires a fiscal Q4, which never appears in 10-Q filings.
  ;; The 10-K FY row must participate: Q4 = FY - 9M YTD.
  (let [f #'edgar.financials/normalized-statement
        facts-ds (ds/->dataset
                  [;; FY2023 quarters via 10-Q filings
                   {:concept "Revenues" :form "10-Q" :val 100
                    :unit "USD" :start "2022-10-01" :end "2022-12-31"
                    :filed "2023-02-01" :fy 2023 :fp "Q1" :frame nil}
                   {:concept "Revenues" :form "10-Q" :val 210
                    :unit "USD" :start "2022-10-01" :end "2023-03-31"
                    :filed "2023-05-01" :fy 2023 :fp "Q2" :frame nil}
                   {:concept "Revenues" :form "10-Q" :val 330
                    :unit "USD" :start "2022-10-01" :end "2023-06-30"
                    :filed "2023-08-01" :fy 2023 :fp "Q3" :frame nil}
                   ;; FY2023 annual — 10-K (only source of Q4 information)
                   {:concept "Revenues" :form "10-K" :val 460
                    :unit "USD" :start "2022-10-01" :end "2023-09-30"
                    :filed "2023-11-15" :fy 2023 :fp "FY" :frame nil}
                   ;; FY2024 Q1 10-Q
                   {:concept "Revenues" :form "10-Q" :val 140
                    :unit "USD" :start "2023-10-01" :end "2023-12-31"
                    :filed "2024-02-01" :fy 2024 :fp "Q1" :frame nil}])
        chains [["Revenue" "Revenues"]]]
    (testing "LTM computed across the fiscal Q4 using the 10-K annual row"
      (let [result (f facts-ds chains "10-Q" :duration nil nil)
            rows (->> (ds/rows result {:nil-missing? true})
                      (sort-by :end)
                      vec)
            q1-fy24-row (last rows)]
        (is (= "2023-12-31" (str (:end q1-fy24-row))))
        (is (= 500 (:val-ltm q1-fy24-row))
            "Q1 FY24 LTM = 140 + Q4(460-330=130) + Q3(120) + Q2(110) = 500")))
    (testing "10-K annual rows are NOT included as output rows of the 10-Q statement"
      (let [result (f facts-ds chains "10-Q" :duration nil nil)]
        (is (= 4 (ds/row-count result))
            "only the four 10-Q observations appear")))
    (testing "LTM is nil when the trailing window is incomplete"
      (let [result (f facts-ds chains "10-Q" :duration nil nil)
            rows (->> (ds/rows result {:nil-missing? true})
                      (sort-by :end)
                      vec)]
        (is (nil? (:val-ltm (first rows)))
            "Q1 FY2023 has no prior three quarters")))))

(defn- fact
  "A companyfacts-shaped row for stubbed statement tests."
  [concept start end val filed & {:keys [form unit] :or {form "10-K" unit "USD"}}]
  {:taxonomy "us-gaap" :concept concept :unit unit :start start :end end
   :val val :accn (str "acc-" filed) :fy nil :fp nil :form form :filed filed
   :frame nil :label "" :description ""})

(deftest non-additive-units-quarterly-test
  ;; regression (AAPL live, 10-Q 2025-06-28): weighted-average shares were
  ;; YTD-differenced and summed, giving an LTM share count ~3x the true one.
  ;; Share counts and per-share amounts are neither differenced nor summed.
  (let [f #'edgar.financials/add-quarterly-and-ltm
        rows (for [[unit li vals] [["shares" "Shares Basic" [15.0 14.9 14.95]]
                                   ["USD/shares" "EPS Diluted" [2.4 1.57 3.97]]
                                   ["USD" "Revenue" [124.0 95.0 219.0]]]
                   [[start end] v] (map vector [["2024-12-29" "2025-03-29"]
                                                ["2025-03-30" "2025-06-28"]
                                                ["2024-12-29" "2025-06-28"]]
                                        vals)]
               {:line-item li :unit unit :start start :end end :val v})
        result (f (ds/->dataset rows) "10-Q" nil)
        by (into {} (map (fn [r] [[(:line-item r) (str (:start r)) (str (:end r))] r]))
                 (ds/rows result {:nil-missing? true}))]
    (testing "a 3-month share count is its own :val-q"
      (is (= 14.9 (:val-q (by ["Shares Basic" "2025-03-30" "2025-06-28"])))))
    (testing "the YTD share-count row takes the directly reported 3-month value"
      (is (= 14.9 (:val-q (by ["Shares Basic" "2024-12-29" "2025-06-28"])))
          "not 14.95 - 15.0 = -0.05"))
    (testing "per-share amounts likewise"
      (is (= 1.57 (:val-q (by ["EPS Diluted" "2024-12-29" "2025-06-28"])))))
    (testing ":val-ltm is nil for non-additive units"
      (is (every? nil? (for [[k r] by
                             :when (not= "Revenue" (first k))]
                         (:val-ltm r)))))
    (testing "currency amounts still difference"
      (is (= 95.0 (:val-q (by ["Revenue" "2024-12-29" "2025-06-28"])))))
    (testing "a quarter reported only inside a YTD share count gets no :val-q"
      (let [out (f (ds/->dataset
                    [{:line-item "Shares Basic" :unit "shares"
                      :start "2024-12-29" :end "2025-03-29" :val 15.0}
                     {:line-item "Shares Basic" :unit "shares"
                      :start "2024-12-29" :end "2025-06-28" :val 14.95}])
                   "10-Q" nil)
            ytd (first (filter #(= "2025-06-28" (str (:end %)))
                               (ds/rows out {:nil-missing? true})))]
        (is (nil? (:val-q ytd)))))))

;;; ---------------------------------------------------------------------------
;;; FSDS operand injection (offline: fsds/cache-enabled? and
;;; fsds/annual-filing-context are stubbed)
;;; ---------------------------------------------------------------------------

(def ^:private fsds-ruleset
  {:fsds {:markers [{:label "D&A Presented on Income Statement"
                     :on-income-statement true
                     :tags ["DepreciationAndAmortization"]}
                    {:label "R&D Not Presented on Income Statement"
                     :on-income-statement false
                     :tags ["ResearchAndDevelopmentExpense"]}]
          :extension-labels [["(?i)fulfil?lment" "Fulfillment Expense"]
                             ["(?i)technologyand(content|infrastructure)"
                              "Technology and Content Expense"]]}})

(defn- fsds-period [start end & {:keys [unit] :or {unit "USD"}}]
  {:line-item "Cost of Revenue" :val 1.0 :unit unit :start start :end end
   :filed "2024-02-02" :form "10-K"})

(deftest fsds-aux-fn-test
  (let [make #'edgar.financials/fsds-aux-fn
        ctx {:placement {"DepreciationAndAmortization" #{"IS" "CF"}}
             :is-extension-values
             [;; 16 days off the fiscal-year end: outside the ±10-day window
              {:tag "FulfillmentExpense" :value 1.0 :end (LocalDate/parse "2023-12-15")}
              ;; within ±10 days (FSDS month-end vs a 52/53-week end date)
              {:tag "FulfillmentExpense" :value 90.0 :end (LocalDate/parse "2024-01-05")}
              ;; a second match for the same label: only the first is kept
              {:tag "FulfilmentCosts" :value 91.0 :end (LocalDate/parse "2023-12-31")}
              {:tag "TechnologyAndInfrastructureExpense" :value 80.0
               :end (LocalDate/parse "2023-12-31")}
              {:tag "SomeOtherExpense" :value 5.0 :end (LocalDate/parse "2023-12-31")}]}
        annual (fsds-period "2023-01-01" "2023-12-31")
        calls (atom [])
        run (fn [form rows & {:keys [enabled? context] :or {enabled? true}}]
              (with-redefs [fsds/cache-enabled? (fn [] enabled?)
                            fsds/annual-filing-context
                            (fn [cik filed & _] (swap! calls conj [cik filed]) (context))]
                (vec ((make "0000320193" fsds-ruleset) form rows))))
        by-li (fn [out] (group-by :line-item out))]
    (testing "extension labels via regex, ±10-day end match, one row per label"
      (let [out (by-li (run "10-K" [annual] :context (constantly ctx)))]
        (is (= [90.0] (mapv :val (get out "Fulfillment Expense"))))
        (is (= [80.0] (mapv :val (get out "Technology and Content Expense"))))
        (is (= "TechnologyAndInfrastructureExpense"
               (:fsds-tag (first (get out "Technology and Content Expense")))))
        (is (not-any? #(= "SomeOtherExpense" (:fsds-tag %)) (apply concat (vals out))))))
    (testing "rows copy the statement period and carry :method :fsds"
      (let [r (first (get (by-li (run "10-K" [annual] :context (constantly ctx)))
                          "Fulfillment Expense"))]
        (is (= ["USD" "2023-01-01" "2023-12-31" :fsds nil]
               [(:unit r) (:start r) (:end r) (:method r) (:concept r)]))))
    (testing "D&A placed on the income statement yields the marker row"
      (let [m (get (by-li (run "10-K" [annual] :context (constantly ctx)))
                   "D&A Presented on Income Statement")]
        (is (= [1.0] (mapv :val m)))))
    (testing "no marker when D&A sits on the cash flow only"
      (let [cf-only (assoc ctx :placement {"DepreciationAndAmortization" #{"CF"}})]
        (is (nil? (get (by-li (run "10-K" [annual] :context (constantly cf-only)))
                       "D&A Presented on Income Statement")))))
    (testing "an :on-income-statement false marker fires only when no tag is on the IS"
      (let [rd (fn [placement]
                 (get (by-li (run "10-K" [annual]
                                  :context (constantly (assoc ctx :placement placement))))
                      "R&D Not Presented on Income Statement"))]
        (is (= [1.0] (mapv :val (rd {"ResearchAndDevelopmentExpense" #{"UN"}}))))
        (is (= [1.0] (mapv :val (rd {}))))
        (is (nil? (rd {"ResearchAndDevelopmentExpense" #{"IS"}})))))
    (testing "quarterly windows and non-USD periods receive nothing"
      (is (empty? (run "10-K" [(fsds-period "2023-10-01" "2023-12-31")]
                       :context (constantly ctx))))
      (is (empty? (run "10-K" [(fsds-period "2023-01-01" "2023-12-31" :unit "EUR")]
                       :context (constantly ctx)))))
    (testing "one context lookup per distinct period, keyed by the filing date"
      (reset! calls [])
      (run "10-K" [annual (assoc annual :line-item "Revenue")] :context (constantly ctx))
      (is (= [["0000320193" "2024-02-02"]] @calls)))
    (testing "a row first reported by a later 10-K does not add that filing's context"
      (reset! calls [])
      (run "10-K" [(assoc annual :line-item "Revenue" :filed "2025-02-01") annual]
           :context (constantly ctx))
      (is (= [["0000320193" "2024-02-02"]] @calls)))
    (testing "10-Q forms and a disabled cache produce no rows"
      (is (empty? (run "10-Q" [annual] :context (constantly ctx))))
      (is (empty? (run "10-K" [annual] :enabled? false :context (constantly ctx)))))
    (testing "a lookup that fails throws instead of giving the values without FSDS"
      (let [ex (try (run "10-K" [annual] :context #(throw (ex-info "HTTP 503" {:status 503})))
                    nil
                    (catch clojure.lang.ExceptionInfo e e))]
        (is (= {:type :edgar.financials/fsds-lookup-failed :cik "0000320193" :filed "2024-02-02"}
               (ex-data ex)))
        (is (= 503 (:status (ex-data (ex-cause ex)))))))
    (testing "a ruleset without an :fsds spec yields no aux fn"
      (is (nil? (make "0000320193" {:rules []}))))))

(deftest fsds-10q-regime-consistency-test
  ;; With FSDS enabled, the 10-K fiscal-year row gets the D&A-on-IS marker
  ;; (COGS copied as reported) while the 10-Q YTD rows never get FSDS
  ;; operands (COGS - D&A). Q4 = FY - 9M then pushed the whole year's D&A
  ;; into Q4. In 10-Q mode the annual rows are built without FSDS operands.
  (let [q (fn [concept start end val form filed] (fact concept start end val filed :form form))
        facts (ds/->dataset
               (concat
                (for [[start end cor da form filed]
                      [["2022-10-01" "2022-12-31" 100.0 10.0 "10-Q" "2023-02-01"]
                       ["2022-10-01" "2023-03-31" 210.0 20.0 "10-Q" "2023-05-01"]
                       ["2022-10-01" "2023-06-30" 330.0 30.0 "10-Q" "2023-08-01"]
                       ["2022-10-01" "2023-09-30" 460.0 40.0 "10-K" "2023-11-03"]
                       ["2023-10-01" "2023-12-31" 140.0 10.0 "10-Q" "2024-02-01"]]
                      row [(q "CostOfRevenue" start end cor form filed)
                           (q "DepreciationDepletionAndAmortization" start end da form filed)]]
                  row)))
        chains [["Cost of Revenue" "CostOfRevenue"]]
        rs reclass/income-ruleset
        reclass {:ruleset rs
                 :aux-fn (#'edgar.financials/reclass-aux-fn facts nil rs)
                 :fsds-aux-fn (#'edgar.financials/fsds-aux-fn "0000320193" rs)}
        build (fn [form]
                (with-redefs [fsds/cache-enabled? (constantly true)
                              fsds/annual-filing-context
                              (fn [& _] {:placement {"DepreciationDepletionAndAmortization" #{"IS"}}
                                         :is-extension-values []})]
                  (vec (ds/rows (#'edgar.financials/normalized-statement
                                 facts chains form :duration nil
                                 fin/income-statement-identities reclass)
                                {:nil-missing? true}))))
        cogs (fn [rows end]
               (first (filter #(and (= "Cost of Revenue (Reclassified)" (:line-item %))
                                    (= end (str (:end %)))
                                    (or (= 3 (:duration-months %))
                                        (= 12 (:duration-months %))))
                              rows)))]
    (testing "the stubbed FSDS context does reach 10-K output (marker rule)"
      (let [fy (cogs (build "10-K") "2023-09-30")]
        (is (= 460.0 (:val fy)))
        (is (= :cost-of-revenue-da-presented (:rule fy)))))
    (testing "10-Q LTM derives Q4 under one rule regime"
      ;; COGS ex D&A by quarter: Q1 90, Q2 100, Q3 110, Q4 (420 - 300) 120,
      ;; next Q1 130 -> LTM 460. Mixing regimes gave Q4 = 460 - 300 = 160.
      (let [q1 (cogs (build "10-Q") "2023-12-31")]
        (is (= 130.0 (:val-q q1)))
        (is (= 460.0 (:val-ltm q1)))))))

(deftest to-wide-ytd-preference-test
  ;; When a 3-month and a YTD row share the same [end line-item], the wide
  ;; pivot must deterministically use the YTD (longest window) row for the
  ;; plain value, and the period-level :val-q from whichever row has it.
  ;; The window is read from :start/:end, in either row order.
  (let [f #'edgar.financials/to-wide
        q {:end "2024-03-31" :start "2024-01-01" :line-item "Revenue" :val 210
           :duration-months 3 :val-q 210 :val-ltm nil}
        ytd {:end "2024-03-31" :start "2023-10-01" :line-item "Revenue" :val 400
             :duration-months 6 :val-q 210 :val-ltm nil}]
    (doseq [rows [[q ytd] [ytd q]]]
      (let [result (f (ds/->dataset rows) "10-Q")
            row (first (ds/rows result {:nil-missing? true}))]
        (testing "one output row for the period"
          (is (= 1 (ds/row-count result))))
        (testing "plain value comes from the YTD (6-month) row"
          (is (= 400 (get row "Revenue"))))
        (testing "(Q) value is the derived quarter"
          (is (= 210 (get row "Revenue (Q)"))))))))

(deftest to-wide-10k-annual-windows-test
  ;; regression (AAPL live): 10-K facts carry quarterly-footnote windows. A Q4
  ;; 3-month row shares the fiscal-year end date, and Q1-Q3 rows end on
  ;; quarter-end dates. The old pick keyed on :duration-months, which 10-K
  ;; output lacked, so FY2018 Net Income came out as the Q4 value (14.125B
  ;; instead of 59.531B) and quarter ends appeared as extra annual rows.
  (let [f #'edgar.financials/to-wide
        rows [{:line-item "Net Income" :start "2017-10-01" :end "2018-09-29" :val 59531.0}
              {:line-item "Net Income" :start "2018-07-01" :end "2018-09-29" :val 14125.0}
              {:line-item "Net Income" :start "2018-04-01" :end "2018-06-30" :val 11519.0}
              {:line-item "Revenue" :start "2018-07-01" :end "2018-09-29" :val 62900.0}
              {:line-item "Revenue" :start "2017-10-01" :end "2018-09-29" :val 265595.0}]
        rows-ds (ds/->dataset rows)]
    (testing "10-K: only the annual window survives, quarter ends vanish"
      (let [result (f rows-ds "10-K")
            out (vec (ds/rows result {:nil-missing? true}))]
        (is (= 1 (ds/row-count result)))
        (is (= "2018-09-29" (:end (first out))))
        (is (= 59531.0 (get (first out) "Net Income")))
        (is (= 265595.0 (get (first out) "Revenue")))))
    (testing "row order does not matter"
      (let [out (first (ds/rows (f (ds/->dataset (reverse rows)) "10-K")
                                {:nil-missing? true}))]
        (is (= 59531.0 (get out "Net Income")))))
    (testing "an irregular (transition-period) window is kept"
      (let [result (f (ds/->dataset [{:line-item "Revenue" :start "2018-01-01"
                                      :end "2018-07-31" :val 7.0}])
                      "10-K")]
        (is (= 1 (ds/row-count result)))))
    (testing "instant rows are unaffected"
      (let [result (f (ds/->dataset [{:line-item "Total Assets" :start nil
                                      :end "2018-09-29" :val 365725.0}])
                      "10-K")]
        (is (= 365725.0 (get (first (ds/rows result {:nil-missing? true}))
                             "Total Assets")))))))

(def ^:private aapl-like-10k-facts
  ;; FY2018 annual row plus the quarterly-footnote rows the same 10-K carries
  [(fact "NetIncomeLoss" "2017-10-01" "2018-09-29" 59531.0 "2018-11-05")
   (fact "NetIncomeLoss" "2018-07-01" "2018-09-29" 14125.0 "2018-11-05")
   (fact "NetIncomeLoss" "2018-04-01" "2018-06-30" 11519.0 "2018-11-05")
   (fact "NetIncomeLoss" "2016-09-25" "2017-09-30" 48351.0 "2017-11-03")
   ;; a later restatement filed after an :as-of cutoff
   (fact "NetIncomeLoss" "2016-09-25" "2017-09-30" 48000.0 "2019-10-31")])

(deftest income-statement-10k-shapes-test
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset aapl-like-10k-facts))]
    (testing ":shape :wide carries the fiscal-year value, one row per fiscal year"
      (let [w (fin/income-statement "X" :industry :standard :shape :wide)
            rows (vec (ds/rows w {:nil-missing? true}))]
        (is (= ["2018-09-29" "2017-09-30"] (mapv (comp str :end) rows)))
        (is (= 59531.0 (get (first rows) "Net Income")))
        (is (= 48000.0 (get (second rows) "Net Income")) "latest restatement")))
    (testing "long 10-K output keeps every window and labels it with :duration-months"
      (let [l (fin/income-statement "X" :industry :standard)
            by-window (into {} (map (juxt (juxt (comp str :start) (comp str :end))
                                          :duration-months))
                            (ds/rows l {:nil-missing? true}))]
        (is (= 12 (by-window ["2017-10-01" "2018-09-29"])))
        (is (= 3 (by-window ["2018-07-01" "2018-09-29"])))
        (is (= 3 (by-window ["2018-04-01" "2018-06-30"])))))
    (testing ":as-of applies to :view :as-reported too"
      (let [r (fin/income-statement "X" :industry :standard :view :as-reported
                                    :as-of "2018-12-31")]
        (is (= 4 (ds/row-count r)))
        (is (every? #(not (pos? (compare (str %) "2018-12-31")))
                    (ds/column r :filed)))))
    (testing ":as-of applies to :normalized wide output"
      (let [w (fin/income-statement "X" :industry :standard :shape :wide
                                    :as-of "2018-12-31")
            fy17 (first (filter #(= "2017-09-30" (str (:end %)))
                                (ds/rows w {:nil-missing? true})))]
        (is (= 48351.0 (get fy17 "Net Income")))))))

(deftest reclassified-view-first-reported-test
  ;; :view :reclassified keeps the value the fiscal year's own 10-K reported;
  ;; the other views keep the latest restatement
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset aapl-like-10k-facts))]
    (let [fy17 (fn [& opts]
                 (->> (ds/rows (apply fin/income-statement "X" :industry :standard
                                      :shape :wide opts)
                               {:nil-missing? true})
                      (filter #(= "2017-09-30" (str (:end %))))
                      first
                      (#(get % "Net Income"))))]
      (testing ":reclassified returns the first-reported value"
        (is (= 48351.0 (fy17 :view :reclassified))))
      (testing ":standardized returns the latest restatement"
        (is (= 48000.0 (fy17 :view :standardized))))
      (testing "the balance sheet and cash flow follow the same rule"
        (with-redefs [xbrl/get-facts-dataset
                      (fn [_ & _]
                        (ds/->dataset
                         [(fact "Assets" nil "2017-09-30" 375.0 "2017-11-03")
                          (fact "Assets" nil "2017-09-30" 370.0 "2018-11-05")]))]
          (let [assets (fn [view]
                         (->> (ds/rows (fin/balance-sheet "X" :view view)
                                       {:nil-missing? true})
                              (filter #(= "Total Assets" (:line-item %)))
                              first :val))]
            (is (= 375.0 (assets :reclassified)))
            (is (= 370.0 (assets :standardized))))))
      (testing "10-Q statements keep the latest value"
        (with-redefs [xbrl/get-facts-dataset
                      (fn [_ & _]
                        (ds/->dataset
                         [(fact "NetIncomeLoss" "2017-07-02" "2017-09-30" 10.0 "2017-11-03"
                                :form "10-Q")
                          (fact "NetIncomeLoss" "2017-07-02" "2017-09-30" 9.0 "2018-11-05"
                                :form "10-Q")]))]
          (is (= [9.0] (->> (ds/rows (fin/income-statement "X" :industry :standard
                                                           :form "10-Q" :view :reclassified)
                                     {:nil-missing? true})
                            (filter #(= "Net Income" (:line-item %)))
                            (mapv :val)))))))))

(deftest reclassified-view-first-reported-across-tags-test
  ;; a restatement under another tag of the chain (MSFT FY2017, ASC 606) must
  ;; not displace the first-reported value of the line item
  (let [asc606 "RevenueFromContractWithCustomerExcludingAssessedTax"
        fy17 ["2016-07-01" "2017-06-30"]
        fy18 ["2017-07-01" "2018-06-30"]
        row (fn [concept [start end] v filed & opts] (apply fact concept start end v filed opts))
        facts [(row "SalesRevenueNet" fy17 89950.0 "2017-08-02")
               (row asc606 fy17 96571.0 "2018-08-03")
               (row asc606 fy18 110360.0 "2018-08-03")
               ;; different quantities: chain priority decides, not the filing
               (row "ProfitLoss" fy17 21300.0 "2017-08-02")
               (row "NetIncomeLoss" fy17 21204.0 "2018-08-03")]
        value (fn [facts line-item end & opts]
                (with-redefs [company/company-cik (fn [t] t)
                              xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset facts))]
                  (->> (ds/rows (apply fin/income-statement "X" :industry :standard opts)
                                {:nil-missing? true})
                       (filter #(and (= line-item (:line-item %)) (= end (str (:end %)))))
                       (mapv :val))))]
    (testing "the fiscal year's own 10-K wins over a preferred tag of the next one"
      (is (= [89950.0] (value facts "Revenue" "2017-06-30" :view :reclassified)))
      (is (= [89950.0] (value facts "Revenue (Reclassified)" "2017-06-30" :view :reclassified))))
    (testing "a year reported only under the new tag keeps it"
      (is (= [110360.0] (value facts "Revenue" "2018-06-30" :view :reclassified))))
    (testing "the other views keep the restatement"
      (is (= [96571.0] (value facts "Revenue" "2017-06-30" :view :standardized))))
    (testing "tags of different scope are still chosen by chain priority"
      (is (= [21204.0] (value facts "Net Income" "2017-06-30" :view :reclassified))))
    (testing "within the first 10-K chain priority decides"
      (is (= [90000.0] (value (conj facts (row "Revenues" fy17 90000.0 "2017-08-02"))
                              "Revenue" "2017-06-30" :view :reclassified))))
    (testing ":as-of before the next 10-K gives the same value"
      (is (= [89950.0] (value facts "Revenue" "2017-06-30"
                              :view :reclassified :as-of "2017-12-31"))))
    (testing "10-Q statements keep the latest value"
      (let [q ["2017-07-01" "2017-09-30"]]
        (is (= [24538.0]
               (value [(row "SalesRevenueNet" q 24000.0 "2017-10-26" :form "10-Q")
                       (row asc606 q 24538.0 "2018-10-24" :form "10-Q")]
                      "Revenue" "2017-09-30" :form "10-Q" :view :reclassified)))))))

(deftest revenue-check-test
  ;; a preferred tag that holds only a part of revenue (or a zero) does not
  ;; displace the total that the same filing has under another tag
  (let [contracts "RevenueFromContractWithCustomerExcludingAssessedTax"
        incl-tax "RevenueFromContractWithCustomerIncludingAssessedTax"
        filed "2024-02-15"
        row (fn [[concept v & [filed-on form]]]
              (fact concept "2023-01-01" "2023-12-31" v (or filed-on filed) :form (or form "10-K")))
        revenue (fn [facts & {:as opts}]
                  (with-redefs [company/company-cik (fn [t] t)
                                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset (mapv row facts)))]
                    (->> (ds/rows (fin/income-statement "X" (merge {:industry :standard} opts))
                                  {:nil-missing? true})
                         (filter #(= "Revenue" (:line-item %)))
                         (mapv (juxt :val :method)))))]
    (testing "a part of revenue gives way to the total, in every labeled view"
      (doseq [view [:normalized :standardized :reclassified]]
        (is (= [[6038.0 :direct]] (revenue [[contracts 761.0] ["Revenues" 6038.0]] :view view))
            (str view))))
    (testing "so does a zero"
      (is (= [[2816.0 :direct]] (revenue [["Revenues" 0.0] ["SalesRevenueNet" 2816.0]]))))
    (testing ":as-reported keeps every tag"
      (with-redefs [company/company-cik (fn [t] t)
                    xbrl/get-facts-dataset
                    (fn [_ & _] (ds/->dataset (mapv row [[contracts 761.0] ["Revenues" 6038.0]])))]
        (is (= #{761.0 6038.0}
               (set (:val (fin/income-statement "X" :industry :standard :view :as-reported)))))))
    (testing "a total with some other income does not replace the preferred tag"
      (is (= [[193.4 :direct]] (revenue [[contracts 193.4] ["Revenues" 202.8]]))))
    (testing "gross profit plus cost confirms the preferred tag, however small"
      (is (= [[70.0 :direct]] (revenue [[contracts 70.0] ["Revenues" 100.0]
                                        ["GrossProfit" 30.0] ["CostOfRevenue" 40.0]]))))
    (testing "or another one, however close"
      (is (= [[100.0 :direct]] (revenue [[contracts 95.0] ["Revenues" 100.0]
                                         ["GrossProfit" 30.0] ["CostOfRevenue" 70.0]]))))
    (testing "but not a smaller one, whose gross profit is that of a side business"
      (is (= [[589.0 :direct]] (revenue [["Revenues" 589.0] ["SalesRevenueGoodsNet" 61.0]
                                         ["GrossProfit" 9.0] ["CostOfGoodsSold" 52.0]]))))
    (testing "revenue including sales taxes is not taken for the total"
      (is (= [[70.0 :direct]] (revenue [[contracts 70.0] [incl-tax 100.0]]))))
    (testing "revenue below gross profit is no value; :standardized derives it"
      (let [facts [["Revenues" 13.0] ["GrossProfit" 21.0] ["CostOfGoodsSold" 302.0]]]
        (is (= [] (revenue facts)))
        (is (= [[323.0 :derived]] (revenue facts :view :standardized)))))
    (testing "a zero that nothing contradicts stays"
      (is (= [[0.0 :direct]] (revenue [["Revenues" 0.0] ["OperatingIncomeLoss" -50.0]]))))
    (testing "revenue below operating income stays when there is no other tag"
      (is (= [[10.0 :direct]] (revenue [["Revenues" 10.0] ["OperatingIncomeLoss" 50.0]]))))
    (testing "a restatement is not undone by the larger value of an older filing"
      (is (= [[60.0 :direct]] (revenue [["SalesRevenueNet" 100.0 "2024-02-15"]
                                        [contracts 60.0 "2025-02-15"]]))))
    (testing "a part that later filings no longer have gives way to their total"
      (is (= [[74.4 :direct]] (revenue [["Revenues" 29.4 "2024-08-08"]
                                        ["SalesRevenueNet" 83.1 "2024-08-08"]
                                        ["SalesRevenueNet" 74.4 "2026-08-09"]])))
      (is (= [[83.1 :direct]] (revenue [["Revenues" 29.4 "2024-08-08"]
                                        ["SalesRevenueNet" 83.1 "2024-08-08"]
                                        ["SalesRevenueNet" 74.4 "2026-08-09"]]
                                       :view :reclassified))))
    (testing "10-Q statements are checked too"
      (is (= [[100.0 :direct]] (revenue [[contracts 20.0 filed "10-Q"] ["Revenues" 100.0 filed "10-Q"]]
                                        :form "10-Q"))))
    (testing "a chain of the caller's is taken as it is"
      (is (= [[761.0 :direct]] (revenue [[contracts 761.0] ["Revenues" 6038.0]]
                                        :concepts [["Revenue" contracts "Revenues"]]))))))

;;; ---------------------------------------------------------------------------
;;; Derived line items (imputation) — :view :standardized
;;; ---------------------------------------------------------------------------

(deftest apply-identities-test
  (let [f #'edgar.financials/apply-identities
        base {:unit "USD" :start "2023-01-01" :end "2023-12-31"
              :filed "2024-02-01" :method :direct}]
    (testing "derives Gross Profit = Revenue - Cost of Revenue when absent"
      (let [rows [(assoc base :line-item "Revenue" :val 100 :concept "Revenues")
                  (assoc base :line-item "Cost of Revenue" :val 60 :concept "CostOfRevenue")]
            result (vec (f rows fin/income-statement-identities))
            gp (first (filter #(= "Gross Profit" (:line-item %)) result))]
        (is (some? gp) "Gross Profit row must be synthesized")
        (is (= 40 (:val gp)))
        (is (= :derived (:method gp)))
        (is (= ["Revenue" "Cost of Revenue"] (:derived-from gp)))
        (is (nil? (:concept gp)))))
    (testing "does not derive when the target is already present"
      (let [rows [(assoc base :line-item "Revenue" :val 100)
                  (assoc base :line-item "Cost of Revenue" :val 60)
                  (assoc base :line-item "Gross Profit" :val 39)]
            result (vec (f rows fin/income-statement-identities))
            gps (filter #(= "Gross Profit" (:line-item %)) result)]
        (is (= 1 (count gps)))
        (is (= 39 (:val (first gps))) "reported value wins over the identity")))
    (testing "does not derive when an operand is missing"
      (let [rows [(assoc base :line-item "Revenue" :val 100)]
            result (vec (f rows fin/income-statement-identities))]
        (is (not (some #(= "Gross Profit" (:line-item %)) result)))))
    (testing "periods are independent — no cross-period mixing"
      (let [rows [(assoc base :line-item "Revenue" :val 100)
                  (assoc base :line-item "Cost of Revenue" :val 60
                         :end "2022-12-31" :start "2022-01-01")]
            result (vec (f rows fin/income-statement-identities))]
        (is (not (some #(= "Gross Profit" (:line-item %)) result))
            "operands from different periods must not combine")))
    (testing ":= identity copies the operand (Total Assets from L+E)"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Total Liabilities and Equity" :val 500}]
            result (vec (f rows fin/balance-sheet-identities))
            ta (first (filter #(= "Total Assets" (:line-item %)) result))]
        (is (= 500 (:val ta)))
        (is (= :derived (:method ta)))))
    (testing "Free Cash Flow = OCF - Capex"
      (let [rows [(assoc base :line-item "Operating Cash Flow" :val 80)
                  (assoc base :line-item "Capex" :val 30)]
            result (vec (f rows fin/cash-flow-identities))
            fcf (first (filter #(= "Free Cash Flow" (:line-item %)) result))]
        (is (= 50 (:val fcf)))))
    (testing "D&A imputed from separately tagged components"
      (let [rows [(assoc base :line-item "Depreciation" :val 40)
                  (assoc base :line-item "Amortization of Intangibles" :val 10)]
            result (vec (f rows fin/cash-flow-identities))
            dna (first (filter #(= "D&A" (:line-item %)) result))]
        (is (= 50 (:val dna)))
        (is (= :derived (:method dna)))))
    (testing "Total Gross Revenue = Interest Income + Noninterest Income (banks)"
      (let [rows [(assoc base :line-item "Interest Income" :val 60)
                  (assoc base :line-item "Noninterest Income" :val 40)]
            result (vec (f rows fin/income-statement-identities))
            tgr (first (filter #(= "Total Gross Revenue" (:line-item %)) result))]
        (is (= 100 (:val tgr)))))
    (testing "Total Equity = SE + NCI when NCI is tagged"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Stockholders Equity" :val 90}
                  {:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Noncontrolling Interest" :val 10}]
            result (vec (f rows fin/balance-sheet-identities))
            te (first (filter #(= "Total Equity" (:line-item %)) result))]
        (is (= 100 (:val te)))
        (is (= ["Stockholders Equity" "Noncontrolling Interest"] (:derived-from te)))))
    (testing "Total Equity falls back to parent equity when NCI is untagged"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Stockholders Equity" :val 90}]
            result (vec (f rows fin/balance-sheet-identities))
            te (first (filter #(= "Total Equity" (:line-item %)) result))]
        (is (= 90 (:val te)))
        (is (= ["Stockholders Equity"] (:derived-from te)))))
    (testing "parent equity re-derived from an including-NCI-only filer"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Total Equity" :val 830
                   :concept "StockholdersEquityIncludingPortionAttributableToNoncontrollingInterest"}
                  {:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Noncontrolling Interest" :val 30}]
            result (vec (f rows fin/balance-sheet-identities))
            se (first (filter #(= "Stockholders Equity" (:line-item %)) result))]
        (is (= 800 (:val se)) "Total Equity - NCI, not the incl-NCI value")
        (is (= ["Total Equity" "Noncontrolling Interest"] (:derived-from se)))))
    (testing "Total Liabilities prefers the NCI-clean subtrahend (L&E - Total Equity)"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Total Liabilities and Equity" :val 1000}
                  {:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Stockholders Equity" :val 90}
                  {:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Noncontrolling Interest" :val 10}]
            result (vec (f rows fin/balance-sheet-identities))
            tl (first (filter #(= "Total Liabilities" (:line-item %)) result))]
        (is (= 900 (:val tl)) "NCI must not be folded into liabilities")
        (is (= ["Total Liabilities and Equity" "Total Equity"] (:derived-from tl)))))
    (testing "Working Capital = Current Assets - Current Liabilities (derived-only)"
      (let [rows [{:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Current Assets" :val 70}
                  {:unit "USD" :start nil :end "2023-12-31" :method :direct
                   :line-item "Current Liabilities" :val 45}]
            result (vec (f rows fin/balance-sheet-identities))
            wc (first (filter #(= "Working Capital" (:line-item %)) result))]
        (is (= 25 (:val wc)))))))

;;; ---------------------------------------------------------------------------
;;; Industry routing
;;; ---------------------------------------------------------------------------

(deftest reclassified-view-industry-gated-test
  ;; the income reclassification rules were fitted on :standard chains — on
  ;; bank/insurance/REIT chains :view :reclassified must equal :standardized
  ;; instead of emitting items whose rules cannot fire
  (let [facts (ds/->dataset
               [{:taxonomy "us-gaap" :concept "InterestAndDividendIncomeOperating"
                 :unit "USD" :start "2023-01-01" :end "2023-12-31" :val 50.0
                 :accn "0001-24-000001" :fy 2023 :fp "FY" :form "10-K"
                 :filed "2024-02-01" :frame nil :label "" :description ""}
                {:taxonomy "us-gaap" :concept "Revenues"
                 :unit "USD" :start "2023-01-01" :end "2023-12-31" :val 100.0
                 :accn "0001-24-000001" :fy 2023 :fp "FY" :form "10-K"
                 :filed "2024-02-01" :frame nil :label "" :description ""}
                {:taxonomy "us-gaap" :concept "DepreciationDepletionAndAmortization"
                 :unit "USD" :start "2023-01-01" :end "2023-12-31" :val 10.0
                 :accn "0001-24-000001" :fy 2023 :fp "FY" :form "10-K"
                 :filed "2024-02-01" :frame nil :label "" :description ""}])
        run (fn [industry]
              (with-redefs [company/company-cik (fn [t] t)
                            xbrl/get-facts-dataset (fn [_ & _] facts)]
                (vec (ds/column (fin/income-statement "X" :view :reclassified
                                                      :industry industry)
                                :method))))]
    (testing "bank chains: no reclassified rows"
      (is (not-any? #{:reclassified} (run :bank))))
    (testing "standard chains: the ruleset applies"
      (is (some #{:reclassified} (run :standard))))))

(deftest industry-for-sic-test
  (testing "banks: SIC 6000-6199 and 6712"
    (is (= :bank (fin/industry-for-sic "6021")))
    (is (= :bank (fin/industry-for-sic 6022)))
    (is (= :bank (fin/industry-for-sic "6712"))))
  (testing "insurers: SIC 6300-6399 and 6411"
    (is (= :insurance (fin/industry-for-sic "6311")))
    (is (= :insurance (fin/industry-for-sic "6411"))))
  (testing "REITs: SIC 6798 and real estate operators 6500-6553"
    (is (= :reit (fin/industry-for-sic "6798")))
    (is (= :reit (fin/industry-for-sic 6798)))
    (is (= :reit (fin/industry-for-sic "6500")))
    (is (= :reit (fin/industry-for-sic "6552"))))
  (testing "everything else is :standard"
    (is (= :standard (fin/industry-for-sic "3571")))
    (is (= :standard (fin/industry-for-sic "6200"))) ; brokers, no chains yet
    (is (= :standard (fin/industry-for-sic nil)))
    (is (= :standard (fin/industry-for-sic "not-a-sic")))))

;;; ---------------------------------------------------------------------------
;;; EDN concept files
;;; ---------------------------------------------------------------------------

(deftest research-and-development-tags-test
  (let [rd (fn [& concepts]
             (with-redefs [company/company-cik identity
                           xbrl/get-facts-dataset
                           (fn [_ & _]
                             (ds/->dataset
                              (vec (for [[concept val] concepts]
                                     {:taxonomy "us-gaap" :concept concept :unit "USD" :val val
                                      :start "2025-01-01" :end "2025-12-31" :form "10-K"
                                      :filed "2026-02-15" :accn "a" :fy 2025 :fp "FY" :frame nil
                                      :label "" :description ""}))))]
               (->> (ds/rows (fin/income-statement "X" :industry :standard))
                    (filter #(= "R&D Expense" (:line-item %)))
                    (mapv :val))))]
    (testing "R&D without acquired in-process research, also of software, is R&D"
      (is (= [40.0] (rd ["ResearchAndDevelopmentExpenseExcludingAcquiredInProcessCost" 40.0])))
      (is (= [30.0] (rd ["ResearchAndDevelopmentExpenseSoftwareExcludingAcquiredInProcessCost" 30.0]))))
    (testing "the total comes first"
      (is (= [50.0] (rd ["ResearchAndDevelopmentExpenseExcludingAcquiredInProcessCost" 40.0]
                        ["ResearchAndDevelopmentExpense" 50.0]))))))

(deftest concept-chains-loaded-from-edn-test
  (testing "standard chains have the expected shape [[label c1 c2 ...] ...]"
    (is (vector? fin/income-statement-concepts))
    (is (every? vector? fin/income-statement-concepts))
    (is (every? #(and (string? (first %)) (every? string? (rest %)))
                fin/income-statement-concepts)))
  (testing "standard income chains include Revenue with fallbacks"
    (let [rev (first (filter #(= "Revenue" (first %)) fin/income-statement-concepts))]
      (is (some? rev))
      (is (some #{"Revenues"} (rest rev)))))
  (testing "bank chains include bank-specific line items"
    (let [labels (set (map first fin/bank-income-concepts))]
      (is (contains? labels "Net Interest Income"))
      (is (contains? labels "Noninterest Income"))))
  (testing "insurance chains include insurance-specific line items"
    (let [labels (set (map first fin/insurance-income-concepts))]
      (is (contains? labels "Premiums Earned"))))
  (testing "REIT chains include REIT-specific line items"
    (let [labels (set (map first fin/reit-income-concepts))]
      (is (contains? labels "Rental Revenue"))
      (is (contains? labels "Property Operating Expense"))
      (is (contains? labels "D&A"))
      (is (contains? labels "Gain on Sale of Real Estate")))
    (let [rental (first (filter #(= "Rental Revenue" (first %)) fin/reit-income-concepts))]
      (is (some #{"OperatingLeaseLeaseIncome"} (rest rental)) "post-ASC 842 tag")
      (is (some #{"OperatingLeasesIncomeStatementLeaseRevenue"} (rest rental)) "pre-ASC 842 tag")))
  (testing "concept maps carry metadata"
    (is (= :bank (:industry fin/bank-income-concept-map)))
    (is (= :reit (:industry fin/reit-income-concept-map)))
    (is (string? (:version fin/income-statement-concept-map)))))

(deftest concepts-for-test
  (testing "returns chains and metadata for each statement"
    (let [{:keys [chains meta]} (fin/concepts-for :income)]
      (is (= fin/income-statement-concepts chains))
      (is (= :standard (:industry meta)))))
  (testing "industry variants"
    (is (= fin/bank-income-concepts
           (:chains (fin/concepts-for :income :industry :bank))))
    (is (= fin/insurance-income-concepts
           (:chains (fin/concepts-for :income :industry :insurance))))
    (is (= fin/reit-income-concepts
           (:chains (fin/concepts-for :income :industry :reit)))))
  (testing "balance and cash-flow"
    (is (= fin/balance-sheet-concepts (:chains (fin/concepts-for :balance))))
    (is (= fin/cash-flow-concepts (:chains (fin/concepts-for :cash-flow))))))

;;; ---------------------------------------------------------------------------
;;; Unmapped concept logging
;;; ---------------------------------------------------------------------------

(deftest unmapped-concepts-test
  (fin/clear-unmapped-concepts!)
  (let [record! #'edgar.financials/record-unmapped!
        facts-ds (ds/->dataset
                  [{:taxonomy "us-gaap" :concept "Revenues" :form "10-K" :val 1}
                   {:taxonomy "us-gaap" :concept "SomeExoticConcept" :form "10-K" :val 2}
                   {:taxonomy "us-gaap" :concept "OtherFormConcept" :form "10-Q" :val 3}
                   {:taxonomy "dei" :concept "EntityCommonStockSharesOutstanding"
                    :form "10-K" :val 4}])
        chains [["Revenue" "Revenues"]]]
    (record! "0000000001" facts-ds chains "10-K")
    (let [reg (fin/unmapped-concepts)]
      (testing "unmatched us-gaap concept for the form is recorded"
        (is (contains? reg "SomeExoticConcept"))
        (is (= 1 (get-in reg ["SomeExoticConcept" :count])))
        (is (contains? (get-in reg ["SomeExoticConcept" :example-ciks]) "0000000001")))
      (testing "chain-matched concepts are not recorded"
        (is (not (contains? reg "Revenues"))))
      (testing "other-form concepts are not recorded"
        (is (not (contains? reg "OtherFormConcept"))))
      (testing "non-us-gaap taxonomies are not recorded"
        (is (not (contains? reg "EntityCommonStockSharesOutstanding")))))
    (record! "0000000002" facts-ds chains "10-K")
    (testing "repeat sightings increment :count and collect example CIKs"
      (let [entry (get (fin/unmapped-concepts) "SomeExoticConcept")]
        (is (= 2 (:count entry)))
        (is (= #{"0000000001" "0000000002"} (:example-ciks entry)))))
    (testing ":top returns most frequent first"
      (let [top (fin/unmapped-concepts :top 1)]
        (is (= "SomeExoticConcept" (ffirst top)))))
    (fin/clear-unmapped-concepts!)
    (testing "clear! empties the registry"
      (is (empty? (fin/unmapped-concepts))))))

(deftest new-line-items-present-test
  ;; Items added in 2026-07.
  (testing "balance sheet chains include the common research variables"
    (let [labels (set (map first fin/balance-sheet-concepts))]
      (is (contains? labels "Accounts Payable"))
      (is (contains? labels "Current Debt"))
      (is (contains? labels "Income Taxes Payable"))
      (is (contains? labels "Preferred Stock"))
      (is (contains? labels "Noncontrolling Interest"))
      (is (contains? labels "Total Equity"))))
  (testing "cash flow chains include issuance/deferred-tax items and D&A components"
    (let [labels (set (map first fin/cash-flow-concepts))]
      (is (contains? labels "Stock Issued"))
      (is (contains? labels "Deferred Taxes (CF)"))
      (is (contains? labels "Depreciation"))
      (is (contains? labels "Amortization of Intangibles"))))
  (testing "standard income chain includes Interest Expense"
    (let [ie (first (filter #(= "Interest Expense" (first %)) fin/income-statement-concepts))]
      (is (some? ie))
      (is (some #{"InterestExpenseDebt"} (rest ie)))))
  (testing "bank/insurance chains include weighted share counts"
    (is (contains? (set (map first fin/bank-income-concepts)) "Shares Basic"))
    (is (contains? (set (map first fin/insurance-income-concepts)) "Shares Diluted"))))

;;; ---------------------------------------------------------------------------
;;; Review fixes (2026-10)
;;; ---------------------------------------------------------------------------

(deftest ten-k-footnote-quarters-do-not-displace-10q-quarters-test
  ;; regression (PG live, 10-Q :view :reclassified, quarter ending 2019-09-30):
  ;; the 10-K's quarterly-footnote rows joined the 10-Q quarter derivation
  ;; and, as directly reported 3-month values, overrode the 10-Q's own
  ;; quarters, so :val-ltm summed a 10-K footnote figure (another rule
  ;; regime) instead of the 10-Q's
  (let [f #'edgar.financials/normalized-statement
        q (fn [start end v form filed] (fact "Revenues" start end v filed :form form))
        facts (ds/->dataset
               [(q "2022-10-01" "2022-12-31" 100.0 "10-Q" "2023-02-01")
                (q "2022-10-01" "2023-03-31" 210.0 "10-Q" "2023-05-01")
                (q "2022-10-01" "2023-06-30" 330.0 "10-Q" "2023-08-01")
                (q "2022-10-01" "2023-09-30" 460.0 "10-K" "2023-11-15")
                (q "2023-10-01" "2023-12-31" 140.0 "10-Q" "2024-02-01")
                ;; quarterly footnote of the FY2024 10-K: same window as the
                ;; 10-Q's Q1, a different figure
                (q "2023-10-01" "2023-12-31" 999.0 "10-K" "2024-11-15")
                ;; and a footnote Q3 of FY2023 that differs from 330 - 210
                (q "2023-04-01" "2023-06-30" 555.0 "10-K" "2023-11-15")])
        rows (->> (ds/rows (f facts [["Revenue" "Revenues"]] "10-Q" :duration nil nil)
                           {:nil-missing? true})
                  (sort-by (juxt :end :start))
                  vec)
        q1 (last rows)]
    (testing "the 10-Q quarter keeps its own value"
      (is (= 140.0 (:val-q q1))))
    (testing "LTM sums the 10-Q quarters and FY - 9M only"
      (is (= 500.0 (:val-ltm q1)) "140 + 130 + 120 + 110, no 999 or 555"))
    (testing "the Q3 YTD row derives its quarter from the 10-Q YTD rows"
      (is (= 120.0 (:val-q (first (filter #(= "2023-06-30" (str (:end %))) rows))))))))

(deftest reclassified-10q-quarters-have-da-test
  ;; a 10-Q's cash flow statement is year to date, so the D&A of the second
  ;; and third quarter exists only as a difference; without it the 3-month
  ;; windows of the income statement had no reclassified D&A, cost of revenue,
  ;; gross profit or operating income before D&A
  (let [q (fn [concept start end v] (fact concept start end v "2023-08-01" :form "10-Q"))
        facts (ds/->dataset
               [(q "CostOfRevenue" "2023-01-01" "2023-03-31" 60.0)
                (q "CostOfRevenue" "2023-04-01" "2023-06-30" 70.0)
                (q "CostOfRevenue" "2023-01-01" "2023-06-30" 130.0)
                (q "DepreciationDepletionAndAmortization" "2023-01-01" "2023-03-31" 10.0)
                (q "DepreciationDepletionAndAmortization" "2023-01-01" "2023-06-30" 22.0)])]
    (with-redefs [company/company-cik (fn [t] t)
                  xbrl/get-facts-dataset (fn [_ & _] facts)]
      (let [rows (ds/rows (fin/income-statement "X" :industry :standard :form "10-Q"
                                                :view :reclassified)
                          {:nil-missing? true})
            v (fn [li start end]
                (:val (first (filter #(and (= li (:line-item %)) (= start (str (:start %)))
                                           (= end (str (:end %))))
                                     rows))))]
        (testing "the second quarter alone: D&A is the difference of the two YTD values"
          (is (= 12.0 (v "D&A (Reclassified)" "2023-04-01" "2023-06-30")))
          (is (= 58.0 (v "Cost of Revenue (Reclassified)" "2023-04-01" "2023-06-30"))))
        (testing "the windows the filer reports are as before"
          (is (= 10.0 (v "D&A (Reclassified)" "2023-01-01" "2023-03-31")))
          (is (= 22.0 (v "D&A (Reclassified)" "2023-01-01" "2023-06-30")))
          (is (= 108.0 (v "Cost of Revenue (Reclassified)" "2023-01-01" "2023-06-30"))))))))

(deftest ten-k-footnote-windows-not-reclassified-test
  ;; regression (PG live): 10-K quarterly-footnote rows were reclassified
  ;; with most operands missing, e.g. "Operating Income (Reclassified)" equal to plain
  ;; operating income, labelled :rule :operating-income
  (let [facts (ds/->dataset
               [(fact "OperatingIncomeLoss" "2022-10-01" "2023-09-30" 400.0 "2023-11-15")
                (fact "RestructuringCharges" "2022-10-01" "2023-09-30" 50.0 "2023-11-15")
                (fact "OperatingIncomeLoss" "2023-07-01" "2023-09-30" 90.0 "2023-11-15")])
        rs reclass/income-ruleset
        out (vec (ds/rows (#'edgar.financials/normalized-statement
                           facts [["Operating Income" "OperatingIncomeLoss"]
                                  ["Restructuring Charges" "RestructuringCharges"]]
                           "10-K" :duration nil fin/income-statement-identities
                           {:ruleset rs
                            :aux-fn (#'edgar.financials/reclass-aux-fn facts nil rs)})
                          {:nil-missing? true}))
        op-income (filter #(= "Operating Income (Reclassified)" (:line-item %)) out)]
    (testing "the fiscal-year window is reclassified"
      (is (= [[12 450.0]] (mapv (juxt :duration-months :val) op-income))))
    (testing "the 3-month footnote window keeps only its as-reported rows"
      (is (= #{:direct} (set (keep #(when (= 3 (:duration-months %)) (:method %)) out)))))))

(deftest ltm-uneven-fiscal-calendar-test
  ;; regression (COST live): a 12/12/12/16-week fiscal year left :val-ltm nil
  ;; for every Q2 and Q3, because the LTM targets were calendar-month offsets
  ;; (±14 days) from the row's end; quarters now chain by adjacency
  (let [d (fn [^LocalDate s n] (str (.plusDays s (long n))))
        fy1 (LocalDate/parse "2022-08-29")
        fy2 (.plusDays fy1 364)
        ;; YTD ends after 12, 24, 36 and 52 weeks
        ytd (fn [start weeks v form filed]
              (fact "Revenues" (str start) (d start (dec (* 7 weeks))) v filed :form form))
        q3m (fn [start from-week weeks v filed]
              (fact "Revenues" (d start (* 7 from-week)) (d start (dec (* 7 (+ from-week weeks))))
                    v filed :form "10-Q"))
        facts (ds/->dataset
               [;; FY1: quarters 10, 11, 12, 20 (Q4 = 53 - 33)
                (ytd fy1 12 10.0 "10-Q" "2022-12-15")
                (ytd fy1 24 21.0 "10-Q" "2023-03-15") (q3m fy1 12 12 11.0 "2023-03-15")
                (ytd fy1 36 33.0 "10-Q" "2023-06-15") (q3m fy1 24 12 12.0 "2023-06-15")
                (ytd fy1 52 53.0 "10-K" "2023-10-15")
                ;; FY2: quarters 13, 14, 15
                (ytd fy2 12 13.0 "10-Q" "2023-12-15")
                (ytd fy2 24 27.0 "10-Q" "2024-03-15") (q3m fy2 12 12 14.0 "2024-03-15")
                (ytd fy2 36 42.0 "10-Q" "2024-06-15") (q3m fy2 24 12 15.0 "2024-06-15")])
        rows (ds/rows (#'edgar.financials/normalized-statement
                       facts [["Revenue" "Revenues"]] "10-Q" :duration nil nil)
                      {:nil-missing? true})
        ltm (into {} (keep #(when (= 3 (:duration-months %)) [(str (:end %)) (:val-ltm %)]))
                  rows)]
    (testing "Q1, Q2 and Q3 of the second year all get an LTM"
      ;; Q1 13 + Q4 20 + Q3 12 + Q2 11; Q2 14 + 13 + 20 + 12; Q3 15 + 14 + 13 + 20
      (is (= {(d fy2 83) 56.0 (d fy2 167) 59.0 (d fy2 251) 62.0}
             (select-keys ltm [(d fy2 83) (d fy2 167) (d fy2 251)]))))
    (testing "the first year's quarters lack a full trailing window"
      (is (nil? (ltm (d fy1 251)))))))

(deftest to-wide-as-reported-and-column-order-test
  (let [f #'edgar.financials/to-wide]
    (testing ":as-reported rows (no :line-item) pivot on :concept"
      ;; regression (AAPL live): (e/income "AAPL" :view :as-reported :shape
      ;; :wide) grouped on the absent :line-item and produced one nil column
      (let [rows [{:concept "Revenues" :start "2022-01-01" :end "2022-12-31" :val 100.0
                   :filed "2023-02-01"}
                  ;; an unduplicated restatement: the later filing wins
                  {:concept "Revenues" :start "2022-01-01" :end "2022-12-31" :val 101.0
                   :filed "2024-02-01"}
                  {:concept "NetIncomeLoss" :start "2022-01-01" :end "2022-12-31" :val 9.0
                   :filed "2023-02-01"}]
            out (first (ds/rows (f (ds/->dataset rows) "10-K") {:nil-missing? true}))]
        (is (= 101.0 (get out "Revenues")))
        (is (= 9.0 (get out "NetIncomeLoss")))
        (is (not (contains? out nil)))))
    (testing ":end first, then line items in the given order, (Q)/(LTM) beside each"
      (let [rows [{:end "2024-03-31" :line-item "Net Income" :val 1 :val-q 1 :val-ltm 4}
                  {:end "2024-03-31" :line-item "Revenue" :val 2 :val-q 2 :val-ltm 8}
                  {:end "2024-03-31" :line-item "Zeta (Test)" :val 3 :val-q 3 :val-ltm 12}
                  {:end "2024-03-31" :line-item "Alpha Extra" :val 4 :val-q 4 :val-ltm 16}]
            result (f (ds/->dataset rows) "10-Q" ["Revenue" "Net Income" "Zeta (Test)"])]
        (is (= [:end
                "Revenue" "Revenue (Q)" "Revenue (LTM)"
                "Net Income" "Net Income (Q)" "Net Income (LTM)"
                "Zeta (Test)" "Zeta (Test) (Q)" "Zeta (Test) (LTM)"
                "Alpha Extra" "Alpha Extra (Q)" "Alpha Extra (LTM)"]
               (vec (ds/column-names result))))))))

(deftest total-liabilities-excludes-mezzanine-test
  ;; regression (DIS FY2023 live): Total Liabilities = L&E - Total Equity
  ;; included the 9.055B redeemable NCI (101.622B instead of 92.567B), and
  ;; Non-Current Liabilities inherited it
  (let [f #'edgar.financials/apply-identities
        row (fn [li v] {:unit "USD" :start nil :end "2023-09-30" :method :direct
                        :line-item li :val v})
        result (vec (f [(row "Total Liabilities and Equity" 1000)
                        (row "Total Equity" 600)
                        (row "Redeemable Noncontrolling Interest" 40)
                        (row "Redeemable Preferred Stock" 10)
                        (row "Current Liabilities" 150)]
                       fin/balance-sheet-identities))
        by (into {} (map (juxt :line-item identity)) result)]
    (is (= 350 (:val (by "Total Liabilities"))))
    (is (= ["Total Liabilities and Equity" "Total Equity"
            "Redeemable Noncontrolling Interest" "Redeemable Preferred Stock"]
           (:derived-from (by "Total Liabilities"))))
    (is (= 200 (:val (by "Non-Current Liabilities"))))
    (testing "equity derived from L&E - Total Liabilities leaves the mezzanine items out too"
      (let [v (fn [rows] (->> (f rows fin/balance-sheet-identities)
                              (filter #(= "Stockholders Equity" (:line-item %))) first :val))]
        (is (= 550 (v [(row "Total Liabilities and Equity" 1000)
                       (row "Total Liabilities" 400)
                       (row "Redeemable Noncontrolling Interest" 40)
                       (row "Redeemable Preferred Stock" 10)])))
        (is (= 520 (v [(row "Total Liabilities and Equity" 1000)
                       (row "Total Liabilities" 400)
                       (row "Noncontrolling Interest" 30)
                       (row "Redeemable Noncontrolling Interest" 40)
                       (row "Redeemable Preferred Stock" 10)])))
        (is (= 600 (v [(row "Total Liabilities and Equity" 1000)
                       (row "Total Liabilities" 400)])))))
    (testing "the mezzanine labels exist in the balance-sheet chains"
      (let [labels (set (map first fin/balance-sheet-concepts))]
        (is (contains? labels "Redeemable Noncontrolling Interest"))
        (is (contains? labels "Redeemable Preferred Stock"))))))

(deftest balance-sheet-10q-has-no-quarterly-columns-test
  ;; instant statements have no windows to difference or sum
  (let [facts (ds/->dataset [(fact "Assets" nil "2024-03-31" 500.0 "2024-05-01" :form "10-Q")])
        result (#'edgar.financials/normalized-statement
                facts [["Total Assets" "Assets"]] "10-Q" :instant nil nil)
        cols (set (ds/column-names result))]
    (is (= 1 (ds/row-count result)))
    (is (not-any? cols [:val-q :val-ltm :duration-months]))))

(deftest derived-rows-drop-operand-metadata-test
  ;; regression (AAPL live): "Gross Profit (Reclassified)" carried the revenue
  ;; operand's :label "Revenue from Contract with Customer..." and :frame
  (let [f #'edgar.financials/apply-identities
        base {:unit "USD" :start "2023-01-01" :end "2023-12-31" :method :direct
              :taxonomy "us-gaap" :accn "acc-1" :fy 2023 :fp "FY" :frame "CY2023"
              :form "10-K"}
        gp (->> (f [(assoc base :line-item "Revenue" :val 100 :concept "Revenues"
                           :label "Revenues label" :description "d" :filed "2024-02-01")
                    (assoc base :line-item "Cost of Revenue" :val 60 :concept "CostOfRevenue"
                           :label "COGS label" :description "d" :filed "2024-03-01")]
                   fin/income-statement-identities)
                (filter #(= "Gross Profit" (:line-item %)))
                first)]
    (is (= 40 (:val gp)))
    (is (every? #(not (contains? gp %)) [:label :description :accn :fy :fp :frame :taxonomy]))
    (is (nil? (:concept gp)))
    (is (= ["USD" "2023-01-01" "2023-12-31" "10-K"] ((juxt :unit :start :end :form) gp)))
    (is (= "2024-03-01" (:filed gp)) "latest operand filing")))

(deftest unmapped-concepts-known-and-per-company-test
  ;; regression (live): one e/income call logged 448 "unmapped" concepts,
  ;; balance-sheet ones like Assets included, and get-financials counted
  ;; every company three times
  (fin/clear-unmapped-concepts!)
  (let [record! #'edgar.financials/record-unmapped!
        facts-ds (ds/->dataset
                  [{:taxonomy "us-gaap" :concept "Assets" :form "10-K" :val 1}
                   {:taxonomy "us-gaap" :concept "NetCashProvidedByUsedInOperatingActivities"
                    :form "10-K" :val 2}
                   {:taxonomy "us-gaap" :concept "CustomTagX" :form "10-K" :val 3}
                   {:taxonomy "us-gaap" :concept "SomeExoticConcept" :form "10-K" :val 4}])]
    (record! "0000000001" facts-ds fin/income-statement-concepts "10-K")
    (testing "concepts of every built-in chain count as known"
      (is (= #{"CustomTagX" "SomeExoticConcept"} (set (keys (fin/unmapped-concepts))))))
    (testing "custom chains count as known too"
      (fin/clear-unmapped-concepts!)
      (record! "0000000001" facts-ds [["X" "CustomTagX"]] "10-K")
      (is (= #{"SomeExoticConcept"} (set (keys (fin/unmapped-concepts))))))
    (testing "repeat calls for one company count it once"
      (record! "0000000001" facts-ds [["X" "CustomTagX"]] "10-K")
      (record! "0000000001" facts-ds [["X" "CustomTagX"]] "10-K")
      (is (= 1 (get-in (fin/unmapped-concepts) ["SomeExoticConcept" :count])))
      (record! "0000000002" facts-ds [["X" "CustomTagX"]] "10-K")
      (is (= 2 (get-in (fin/unmapped-concepts) ["SomeExoticConcept" :count]))))
    (testing "clear! also forgets which companies were seen"
      (fin/clear-unmapped-concepts!)
      (record! "0000000001" facts-ds [["X" "CustomTagX"]] "10-K")
      (is (= 1 (get-in (fin/unmapped-concepts) ["SomeExoticConcept" :count]))))
    (fin/clear-unmapped-concepts!)))

(deftest get-financials-single-fetch-and-nil-view-test
  (let [calls (atom [])
        facts (ds/->dataset [(fact "Revenues" "2023-01-01" "2023-12-31" 100.0 "2024-02-01")
                             (fact "Assets" nil "2023-12-31" 500.0 "2024-02-01")])]
    (with-redefs [company/company-cik (fn [t] t)
                  xbrl/get-facts-dataset (fn [cik & opts] (swap! calls conj [cik opts]) facts)]
      (let [out (fin/get-financials "X" :view nil :industry :standard)]
        (testing "a nil :view means :normalized"
          (is (= #{:direct} (set (ds/column (:income-statement out) :method)))))
        (testing "the facts are fetched once, unsorted"
          (is (= [["X" [:sort nil]]] @calls))))
      (testing "single statements accept a nil :view too"
        (is (= 1 (ds/row-count (fin/balance-sheet "X" :view nil))))))
    (fin/clear-unmapped-concepts!)))

(deftest failed-sic-lookup-throws-test
  (testing "no fallback to the standard chains when the SIC code cannot be read"
    (with-redefs [company/company-cik (fn [t] t)
                  company/company-metadata (fn [_] (throw (ex-info "HTTP 503" {:status 503})))
                  xbrl/get-facts-dataset (fn [& _] (ds/->dataset []))]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"HTTP 503" (fin/income-statement "X")))
      (is (some? (fin/income-statement "X" :industry :standard)))
      (is (some? (fin/balance-sheet "X"))))))

;;; ---------------------------------------------------------------------------
;;; Transition reports (10-KT, 10-QT)
;;; ---------------------------------------------------------------------------

(deftest form-or-amendment-test
  (testing "a form takes its amendment and its transition report"
    (doseq [[form fact-form] [["10-K" "10-K"] ["10-K" "10-K/A"] ["10-K" "10-KT"] ["10-K" "10-KT/A"]
                              ["10-Q" "10-Q"] ["10-Q" "10-Q/A"] ["10-Q" "10-QT"] ["10-Q" "10-QT/A"]
                              ["10-KT" "10-KT"] ["10-KT" "10-KT/A"] ["10-K/A" "10-K/A"]
                              ["10-KT/A" "10-KT/A"] ["8-K" "8-K/A"]]]
      (is (util/form-or-amendment? form fact-form) [form fact-form])))
  (testing "and nothing else"
    (doseq [[form fact-form] [["10-K" "10-Q"] ["10-K" "10-QT"] ["10-Q" "10-KT"] ["10-K" "10-K405"]
                              ["10-K/A" "10-K"] ["10-K/A" "10-KT/A"] ["10-KT" "10-K"]
                              ["10-KT" "10-K/A"] ["10-KT/A" "10-KT"] ["10-K" nil]]]
      (is (not (util/form-or-amendment? form fact-form)) [form fact-form])))
  (testing "the annual reports themselves"
    (is (= [true true false false false false]
           (mapv util/annual-report? ["10-K" "10-KT" "10-K/A" "10-KT/A" "10-Q" nil]))))
  (testing "the forms of foreign filers stand in for 10-K and 10-Q"
    (doseq [[form fact-form] [["10-K" "20-F"] ["10-K" "20-F/A"] ["10-K" "40-F"] ["10-K" "40-F/A"]
                              ["10-Q" "6-K"] ["10-Q" "6-K/A"] ["20-F" "20-F"] ["20-F" "20-F/A"]]]
      (is (util/form-or-amendment? form fact-form) [form fact-form]))
    (doseq [[form fact-form] [["10-K" "6-K"] ["10-Q" "20-F"] ["20-F" "10-K"] ["20-F" "40-F"]
                              ["6-K" "10-Q"]]]
      (is (not (util/form-or-amendment? form fact-form)) [form fact-form]))
    (is (= [true true false false false]
           (mapv util/annual-report? ["20-F" "40-F" "20-F/A" "6-K" "8-K"])))
    (is (= [true true true true false false false]
           (mapv util/annual-amendment? ["10-K/A" "10-KT/A" "20-F/A" "40-F/A" "10-K" "10-Q/A" nil])))
    (is (= ["10-K" "10-K" "10-Q" "10-K" "10-KT" "8-K"]
           (mapv util/report-form ["20-F" "40-F" "6-K" "10-K" "10-KT" "8-K"])))))

(def ^:private transition-facts
  ;; a company that moved its year end from June to December: a 10-KT for the
  ;; six months in between, whose figures the next 10-K repeats in millions
  [(fact "Assets" nil "2015-06-30" 5100.0 "2015-08-20")
   (fact "Assets" nil "2015-12-31" 5353.556 "2016-02-26" :form "10-KT")
   (fact "Assets" nil "2015-12-31" 5324.0 "2017-02-24")
   (fact "Assets" nil "2015-12-31" 5360.0 "2016-04-01" :form "10-KT/A")
   (fact "Liabilities" nil "2015-12-31" 3405.611 "2016-02-26" :form "10-KT")
   (fact "NetIncomeLoss" "2015-07-01" "2015-12-31" 180.0 "2016-02-26" :form "10-KT")
   (fact "NetIncomeLoss" "2015-07-01" "2015-09-30" 80.0 "2015-11-05" :form "10-QT")])

(deftest transition-reports-test
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset transition-facts))]
    (let [cell (fn [line-item end rows]
                 (->> rows
                      (filter #(and (= line-item (:line-item %)) (= end (str (:end %)))))
                      (mapv (juxt :val :form))))
          balance (fn [& opts] (ds/rows (apply fin/balance-sheet "X" opts) {:nil-missing? true}))
          income (fn [& opts] (ds/rows (apply fin/income-statement "X" :industry :standard opts)
                                       {:nil-missing? true}))]
      (testing "the balance sheet of a 10-KT is read, with what no later 10-K repeats"
        (is (= [[3405.611 "10-KT"]] (cell "Total Liabilities" "2015-12-31" (balance))))
        (is (= [[5353.556 "10-KT"]] (cell "Total Assets" "2015-12-31" (balance :as-of "2016-03-01")))))
      (testing "later filings restate it, as they do a 10-K"
        (is (= [[5360.0 "10-KT/A"]] (cell "Total Assets" "2015-12-31" (balance :as-of "2016-12-31"))))
        (is (= [[5324.0 "10-K"]] (cell "Total Assets" "2015-12-31" (balance)))))
      (testing ":reclassified keeps what the 10-KT reported first, not its amendment"
        (is (= [[5353.556 "10-KT"]] (cell "Total Assets" "2015-12-31" (balance :view :reclassified)))))
      (testing "the months of the transition period are a period of the income statement"
        (is (= [[180.0 "10-KT"]] (cell "Net Income" "2015-12-31" (income)))))
      (testing "10-Q statements read a 10-QT"
        (is (= [[80.0 "10-QT"]] (cell "Net Income" "2015-09-30" (income :form "10-Q")))))
      (testing ":form \"10-KT\" gives the transition reports alone"
        (is (= #{"10-KT" "10-KT/A"} (set (map :form (balance :form "10-KT" :view :as-reported)))))))))

(def ^:private amended-facts
  ;; AAPL FY2009: 10-K in October 2009, restated by a 10-K/A in January 2010,
  ;; repeated by the next 10-K
  [(fact "SalesRevenueNet" "2008-09-28" "2009-09-26" 36537.0 "2009-10-27")
   (fact "SalesRevenueNet" "2008-09-28" "2009-09-26" 42905.0 "2010-01-25" :form "10-K/A")
   (fact "SalesRevenueNet" "2008-09-28" "2009-09-26" 42905.0 "2010-10-27")
   (fact "NetIncomeLoss" "2009-09-27" "2009-12-26" 3000.0 "2010-01-20" :form "10-Q")
   (fact "NetIncomeLoss" "2009-09-27" "2009-12-26" 3378.0 "2010-01-28" :form "10-Q/A")])

(deftest amendments-in-statements-test
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset amended-facts))]
    (let [vals-of (fn [& opts]
                    (mapv (juxt :val :form)
                          (ds/rows (apply fin/income-statement "X" :industry :standard opts)
                                   {:nil-missing? true})))]
      (testing "a restatement counts from the day of the 10-K/A"
        (is (= [[36537.0 "10-K"]] (vals-of :as-of "2010-01-24")))
        (is (= [[42905.0 "10-K/A"]] (vals-of :as-of "2010-01-25")))
        (is (= [[42905.0 "10-K"]] (vals-of :as-of "2010-12-31"))))
      (testing "10-Q statements read 10-Q/As"
        (is (= [[3000.0 "10-Q"]] (vals-of :form "10-Q" :as-of "2010-01-27")))
        (is (= [[3378.0 "10-Q/A"]] (vals-of :form "10-Q"))))
      (testing ":as-reported has the rows of both"
        (is (= 3 (count (vals-of :view :as-reported)))))
      (testing "an amendment asked for by name gives only amendments"
        (is (= [[42905.0 "10-K/A"]] (vals-of :form "10-K/A"))))
      (testing ":reclassified keeps the first 10-K"
        (is (= #{[36537.0 "10-K"]}
               (set (vals-of :view :reclassified :as-of "2010-02-01"))
               (set (vals-of :view :reclassified))))))))

;;; ---------------------------------------------------------------------------
;;; Foreign filers: Forms 20-F, 40-F and 6-K, IFRS
;;; ---------------------------------------------------------------------------

(defn- ifrs
  "A fact of the IFRS taxonomy, from a 20-F unless :form says otherwise."
  [concept start end val filed & {:keys [form unit] :or {form "20-F" unit "EUR"}}]
  (assoc (fact concept start end val filed :form form :unit unit) :taxonomy "ifrs-full"))

(def ^:private ifrs-facts
  ;; a software company that reports in euros, with a translation of its
  ;; latest revenue into dollars
  [(ifrs "Revenue" "2024-01-01" "2024-12-31" 1000.0 "2025-03-01")
   (ifrs "Revenue" "2024-01-01" "2024-12-31" 1080.0 "2025-03-01" :unit "USD")
   (ifrs "CostOfSales" "2024-01-01" "2024-12-31" 400.0 "2025-03-01")
   (ifrs "ProfitLossFromOperatingActivities" "2024-01-01" "2024-12-31" 250.0 "2025-03-01")
   (ifrs "FinanceCosts" "2024-01-01" "2024-12-31" 20.0 "2025-03-01")
   (ifrs "ProfitLossBeforeTax" "2024-01-01" "2024-12-31" 230.0 "2025-03-01")
   (ifrs "IncomeTaxExpenseContinuingOperations" "2024-01-01" "2024-12-31" 50.0 "2025-03-01")
   (ifrs "ProfitLoss" "2024-01-01" "2024-12-31" 180.0 "2025-03-01")
   (ifrs "ProfitLossAttributableToOwnersOfParent" "2024-01-01" "2024-12-31" 170.0 "2025-03-01")
   (ifrs "Revenue" "2023-01-01" "2023-12-31" 900.0 "2024-03-01")
   (ifrs "Revenue" "2023-01-01" "2023-12-31" 880.0 "2025-03-01")
   (ifrs "Revenue" "2023-01-01" "2023-12-31" 870.0 "2024-06-01" :form "20-F/A")
   (ifrs "Revenue" "2025-01-01" "2025-06-30" 560.0 "2025-08-01" :form "6-K")
   (ifrs "Revenue" "2025-01-01" "2025-03-31" 270.0 "2025-05-01" :form "6-K")
   (ifrs "Assets" nil "2024-12-31" 3000.0 "2025-03-01")
   (ifrs "Liabilities" nil "2024-12-31" 1800.0 "2025-03-01")
   (ifrs "Equity" nil "2024-12-31" 1200.0 "2025-03-01")
   (ifrs "NoncontrollingInterests" nil "2024-12-31" 100.0 "2025-03-01")
   (ifrs "CurrentLiabilities" nil "2024-12-31" 700.0 "2025-03-01")
   (ifrs "LongtermBorrowings" nil "2024-12-31" 500.0 "2025-03-01")
   (ifrs "NoncurrentLeaseLiabilities" nil "2024-12-31" 60.0 "2025-03-01")
   (ifrs "ShorttermBorrowings" nil "2024-12-31" 40.0 "2025-03-01")
   (ifrs "CurrentLeaseLiabilities" nil "2024-12-31" 15.0 "2025-03-01")
   (ifrs "CashFlowsFromUsedInOperatingActivities" "2024-01-01" "2024-12-31" 300.0 "2025-03-01")
   (ifrs "PurchaseOfPropertyPlantAndEquipmentClassifiedAsInvestingActivities"
         "2024-01-01" "2024-12-31" 80.0 "2025-03-01")
   (ifrs "PaymentsOfLeaseLiabilitiesClassifiedAsFinancingActivities"
         "2024-01-01" "2024-12-31" 18.0 "2025-03-01")])

(defn- line-values
  "{line-item val} of the rows that end on `end` in `unit`."
  [rows end unit]
  (into {} (for [r rows :when (and (= end (str (:end r))) (= unit (:unit r)))]
             [(:line-item r) (:val r)])))

(deftest ifrs-statements-test
  (with-redefs [company/company-cik (fn [t] t)
                company/company-metadata (fn [_] {:sic "7372"})
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset ifrs-facts))]
    (let [rows #(ds/rows % {:nil-missing? true})
          income (fn [& opts] (rows (apply fin/income-statement "X" opts)))
          balance (fn [& opts] (rows (apply fin/balance-sheet "X" opts)))
          cash (fn [& opts] (rows (apply fin/cash-flow "X" opts)))]
      (testing "the income statement of a 20-F under the usual labels, without asking for the form"
        (is (= {"Revenue" 1000.0 "Cost of Revenue" 400.0 "Operating Income" 250.0
                "Interest Expense" 20.0 "Pre-Tax Income" 230.0 "Income Tax Expense" 50.0
                "Net Income" 170.0}
               (line-values (income) "2024-12-31" "EUR")))
        (is (= #{"20-F"} (set (map :form (income))))))
      (testing ":form \"20-F\" and \"40-F\" ask for the same annual statement"
        (is (= (income) (income :form "20-F") (income :form "40-F"))))
      (testing "identities work on the shared labels"
        (is (= 600.0 ((line-values (income :view :standardized) "2024-12-31" "EUR")
                      "Gross Profit"))))
      (testing "the balance sheet, with the lease liabilities of IFRS 16 in the debt"
        (let [m (line-values (balance :view :reclassified) "2024-12-31" "EUR")]
          (is (= [3000.0 1800.0 1200.0 1100.0]
                 (mapv m ["Total Assets" "Total Liabilities" "Total Equity" "Stockholders Equity"])))
          (is (= 60.0 (m "Lease Liability (Non-Current)")))
          (is (= 560.0 (m "Long-Term Debt (Reclassified)")))
          (is (= 55.0 (m "Current Debt (Reclassified)")))))
      (testing "the cash flow statement"
        (is (= {"Operating Cash Flow" 300.0 "Capex" 80.0 "Lease Payments" 18.0
                "Free Cash Flow" 220.0}
               (line-values (cash :view :standardized) "2024-12-31" "EUR"))))
      (testing "the latest restatement wins, also one in an amendment or a later 20-F"
        (is (= 880.0 ((line-values (income) "2023-12-31" "EUR") "Revenue")))
        (is (= 870.0 ((line-values (income :as-of "2024-12-31") "2023-12-31" "EUR") "Revenue"))))
      (testing ":reclassified keeps what the 20-F of the year reported, and adds no income rules"
        (let [reclassified (income :view :reclassified)]
          (is (= 900.0 ((line-values reclassified "2023-12-31" "EUR") "Revenue")))
          (is (not-any? #(= :reclassified (:method %)) reclassified))))
      (testing "interim statements read the 6-K, with the 20-F for the year before"
        (let [interim (income :form "10-Q")]
          (is (= #{"6-K"} (set (map :form interim))))
          (is (= (set interim) (set (income :form "6-K"))))
          (is (= [[3 270.0 270.0] [6 560.0 290.0]]
                 (sort (map (juxt :duration-months :val :val-q) interim))))))
      (testing "wide: the reporting currency has the plain label, a translation its unit"
        (let [wide (first (rows (fin/income-statement "X" :shape :wide)))]
          (is (= [1000.0 1080.0] (mapv wide ["Revenue" "Revenue (USD)"])))
          (is (not (contains? wide "Net Income (USD)"))))))))

(def ^:private changed-standard-facts
  ;; US GAAP until fiscal 2020, IFRS from 2021 on; the first IFRS report
  ;; repeats 2020 under the new standard
  [(fact "Revenues" "2019-01-01" "2019-12-31" 700.0 "2020-03-01" :form "20-F" :unit "JPY")
   (fact "Revenues" "2020-01-01" "2020-12-31" 800.0 "2021-03-01" :form "20-F" :unit "JPY")
   (fact "NetIncomeLoss" "2020-01-01" "2020-12-31" 60.0 "2021-03-01" :form "20-F" :unit "JPY")
   (ifrs "Revenue" "2020-01-01" "2020-12-31" 790.0 "2022-03-01" :unit "JPY")
   (ifrs "Revenue" "2021-01-01" "2021-12-31" 850.0 "2022-03-01" :unit "JPY")
   (ifrs "ProfitLossAttributableToOwnersOfParent" "2021-01-01" "2021-12-31" 70.0 "2022-03-01"
         :unit "JPY")])

(deftest changed-accounting-standard-test
  (let [standards #'edgar.financials/accounting-standards
        revenue (fn [facts]
                  (with-redefs [company/company-cik (fn [t] t)
                                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset facts))]
                    (->> (ds/rows (fin/income-statement "X" :industry :standard) {:nil-missing? true})
                         (filter #(= "Revenue" (:line-item %)))
                         (map (juxt :end :val :taxonomy))
                         sort)))]
    (testing "the taxonomy of the latest filing comes first"
      (is (= ["us-gaap"] (standards (ds/->dataset []))))
      (is (= ["us-gaap"] (standards (ds/->dataset amended-facts))))
      (is (= ["ifrs-full" "us-gaap"] (standards (ds/->dataset ifrs-facts))))
      (is (= ["ifrs-full" "us-gaap"] (standards (ds/->dataset changed-standard-facts)))))
    (testing "one statement over both standards; the current one wins for a year under both"
      (is (= [["2019-12-31" 700.0 "us-gaap"] ["2020-12-31" 790.0 "ifrs-full"]
              ["2021-12-31" 850.0 "ifrs-full"]]
             (revenue changed-standard-facts))))
    (testing "and the other way round, for a company that went to US GAAP"
      (let [facts (conj changed-standard-facts
                        (fact "Revenues" "2021-01-01" "2021-12-31" 845.0 "2023-03-01" :unit "JPY")
                        (fact "Revenues" "2022-01-01" "2022-12-31" 900.0 "2023-03-01" :unit "JPY"))]
        (is (= ["us-gaap" "ifrs-full"] (standards (ds/->dataset facts))))
        (is (= [["2019-12-31" 700.0 "us-gaap"] ["2020-12-31" 800.0 "us-gaap"]
                ["2021-12-31" 845.0 "us-gaap"] ["2022-12-31" 900.0 "us-gaap"]]
               (revenue facts)))))))

(deftest us-gaap-foreign-filer-test
  ;; about half of the foreign filers report under US GAAP: the chains are the
  ;; usual ones, and so are the rules of the reclassified view
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset
                (fn [_ & _]
                  (ds/->dataset
                   [(fact "Revenues" "2024-01-01" "2024-12-31" 1000.0 "2025-04-01" :form "20-F" :unit "CNY")
                    (fact "CostOfRevenue" "2024-01-01" "2024-12-31" 600.0 "2025-04-01" :form "20-F" :unit "CNY")
                    (fact "DepreciationDepletionAndAmortization" "2024-01-01" "2024-12-31" 50.0
                          "2025-04-01" :form "20-F" :unit "CNY")
                    (fact "Revenues" "2024-01-01" "2024-12-31" 990.0 "2026-04-01" :form "20-F" :unit "CNY")]))]
    (let [rows (ds/rows (fin/income-statement "X" :industry :standard :view :reclassified)
                        {:nil-missing? true})
          m (line-values rows "2024-12-31" "CNY")]
      (is (= 1000.0 (m "Revenue")) "first reported by the 20-F of the year")
      (is (= 550.0 (m "Cost of Revenue (Reclassified)"))))))

(deftest ifrs-chains-test
  (testing "concepts-for gives the IFRS chains by taxonomy"
    (let [{:keys [chains meta]} (fin/concepts-for :income :taxonomy "ifrs-full")]
      (is (= fin/ifrs-income-statement-concepts chains))
      (is (= "ifrs-full" (:taxonomy meta))))
    (is (= fin/ifrs-balance-sheet-concepts (:chains (fin/concepts-for :balance :taxonomy "ifrs-full"))))
    (is (= fin/ifrs-cash-flow-concepts (:chains (fin/concepts-for :cash-flow :taxonomy "ifrs-full"))))
    (is (= fin/ifrs-bank-income-concepts
           (:chains (fin/concepts-for :income :industry :bank :taxonomy "ifrs-full"))))
    (is (= fin/ifrs-income-statement-concepts
           (:chains (fin/concepts-for :income :industry :reit :taxonomy "ifrs-full")))
        "an industry without IFRS chains falls back to the standard ones")
    (is (thrown? clojure.lang.ExceptionInfo (fin/concepts-for :income :taxonomy "uk-gaap"))))
  (testing "a concept stands in one chain of a statement only"
    (doseq [chains [fin/ifrs-income-statement-concepts fin/ifrs-balance-sheet-concepts
                    fin/ifrs-cash-flow-concepts fin/ifrs-bank-income-concepts]]
      (is (apply distinct? (mapcat rest chains)))))
  (testing "merged chains keep the labels of the first set in order and add the others' concepts"
    (let [merge-chains #'edgar.financials/merge-chains]
      (is (= [["Revenue" "Revenue" "Revenues"] ["Finance Income" "FinanceIncome"]
              ["Net Income" "ProfitLoss" "NetIncomeLoss"] ["R&D Expense" "ResearchAndDevelopmentExpense"]]
             (merge-chains [["Revenue" "Revenue"] ["Finance Income" "FinanceIncome"]
                            ["Net Income" "ProfitLoss"]]
                           [["Revenue" "Revenues"] ["Net Income" "NetIncomeLoss" "ProfitLoss"]
                            ["R&D Expense" "ResearchAndDevelopmentExpense"]])))))
  (testing "an IFRS bank gets the bank lines"
    (with-redefs [company/company-cik (fn [t] t)
                  company/company-metadata (fn [_] {:sic "6029"})
                  xbrl/get-facts-dataset
                  (fn [_ & _]
                    (ds/->dataset
                     [(ifrs "RevenueFromInterest" "2024-01-01" "2024-12-31" 900.0 "2025-03-01"
                            :form "40-F" :unit "CAD")
                      (ifrs "InterestRevenueExpense" "2024-01-01" "2024-12-31" 300.0 "2025-03-01"
                            :form "40-F" :unit "CAD")
                      (ifrs "ProfitLoss" "2024-01-01" "2024-12-31" 160.0 "2025-03-01"
                            :form "40-F" :unit "CAD")]))]
      (is (= {"Interest Income" 900.0 "Net Interest Income" 300.0 "Net Income" 160.0}
             (line-values (ds/rows (fin/income-statement "X") {:nil-missing? true})
                          "2024-12-31" "CAD"))))))
