(ns edgar.ratios-test
  (:require [clojure.test :refer [deftest is testing]]
            [edgar.api :as e]
            [edgar.company :as company]
            [edgar.ratios :as ratios]
            [edgar.xbrl :as xbrl]
            [tech.v3.dataset :as ds]))

(defn- fact
  [concept start end val filed]
  {:taxonomy "us-gaap" :concept concept :unit "USD" :start start :end end
   :val val :accn (str "acc-" filed) :fy nil :fp nil :form "10-K" :filed filed
   :frame nil :label "" :description ""})

(def ^:private facts
  ;; two fiscal years of an invented company; FY2023 net income is restated
  ;; in the 10-K for 2024, and the ratios must not use the restated value
  (let [y1 ["2022-01-01" "2022-12-31" "2023-02-15"]
        y2 ["2023-01-01" "2023-12-31" "2024-02-15"]
        flow (fn [[start end filed] concept v] (fact concept start end v filed))
        stock (fn [[_ end filed] concept v] (fact concept nil end v filed))]
    (concat
     [(flow y1 "Revenues" 800.0) (flow y1 "NetIncomeLoss" 80.0)
      (stock y1 "Assets" 900.0) (stock y1 "StockholdersEquity" 400.0)]
     [(flow y2 "Revenues" 1000.0) (flow y2 "CostOfRevenue" 600.0)
      (flow y2 "OperatingIncomeLoss" 200.0) (flow y2 "NetIncomeLoss" 120.0)
      (flow y2 "IncomeLossFromContinuingOperationsBeforeIncomeTaxesExtraordinaryItemsNoncontrollingInterest" 150.0)
      (flow y2 "IncomeTaxExpenseBenefit" 30.0) (flow y2 "InterestExpense" 20.0)
      (flow y2 "DepreciationDepletionAndAmortization" 50.0)
      (flow y2 "NetCashProvidedByUsedInOperatingActivities" 180.0)
      (flow y2 "PaymentsToAcquirePropertyPlantAndEquipment" 80.0)
      (stock y2 "Assets" 1100.0) (stock y2 "AssetsCurrent" 500.0)
      (stock y2 "InventoryNet" 100.0) (stock y2 "LiabilitiesCurrent" 250.0)
      (stock y2 "StockholdersEquity" 600.0)
      (stock y2 "CashAndCashEquivalentsAtCarryingValue" 70.0)
      (stock y2 "LongTermDebtNoncurrent" 300.0) (stock y2 "DebtCurrent" 50.0)
      (stock y2 "OperatingLeaseLiabilityNoncurrent" 25.0)]
     ;; the restatement, in the next 10-K
     [(fact "NetIncomeLoss" "2023-01-01" "2023-12-31" 90.0 "2025-02-15")
      ;; a three-month window of the 10-K's notes: no year
      (fact "Revenues" "2023-10-01" "2023-12-31" 260.0 "2024-02-15")])))

(defn- stubbed [f]
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset (vec facts)))]
    (f)))

(deftest ratios-test
  (stubbed
   (fn []
     (let [rows (ds/rows (ratios/ratios "X" :industry :standard) {:nil-missing? true})
           v (fn [end ratio] (:val (first (filter #(and (= end (:end %)) (= ratio (:ratio %))) rows))))
           close? (fn [a b] (and b (< (Math/abs (- (double a) (double b))) 1e-9)))]
       (testing "margins of the year"
         (is (close? 0.4 (v "2023-12-31" "Gross Margin")) "derived gross profit 400 / 1000")
         (is (close? 0.2 (v "2023-12-31" "Operating Margin")))
         (is (close? 0.25 (v "2023-12-31" "EBITDA Margin")) "(200 + 50) / 1000")
         (is (close? 0.1 (v "2023-12-31" "FCF Margin")) "(180 - 80) / 1000")
         (is (close? 0.2 (v "2023-12-31" "Effective Tax Rate"))))
       (testing "the first-reported net income, not the restated one"
         (is (close? 0.12 (v "2023-12-31" "Net Margin"))))
       (testing "returns divide by the average of opening and closing balance"
         (is (close? 0.24 (v "2023-12-31" "ROE")) "120 / ((400 + 600) / 2)")
         (is (close? 0.12 (v "2023-12-31" "ROA")) "120 / ((900 + 1100) / 2)")
         (is (close? 1.0 (v "2023-12-31" "Asset Turnover"))))
       (testing "liquidity"
         (is (close? 2.0 (v "2023-12-31" "Current Ratio")))
         (is (close? 1.6 (v "2023-12-31" "Quick Ratio")) "(500 - 100) / 250"))
       (testing "debt is long-term and current debt with the lease liabilities"
         (is (close? 0.625 (v "2023-12-31" "Debt to Equity")) "(300 + 25 + 50) / 600")
         (is (close? 1.22 (v "2023-12-31" "Net Debt to EBITDA")) "(375 - 70) / 250")
         (is (close? 10.0 (v "2023-12-31" "Interest Coverage"))))
       (testing "the first year has no opening balance, so no returns"
         (is (close? 0.1 (v "2022-12-31" "Net Margin")))
         (is (nil? (v "2022-12-31" "ROE")))
         (is (nil? (v "2022-12-31" "Gross Margin")) "no cost line that year"))
       (testing "newest year first, the parts of each ratio beside it"
         (is (= "2023-12-31" (:end (first rows))))
         (is (= [400.0 1000.0] ((juxt :numerator :denominator) (first rows)))))))))

(deftest ratios-wide-and-api-test
  (stubbed
   (fn []
     (let [wide (e/ratios "X" :shape :wide :industry :standard)]
       (testing "one row per year, the ratios in the order of the definitions"
         (is (= ["2023-12-31" "2022-12-31"] (mapv str (ds/column wide :end))))
         (is (= [:end "Gross Margin" "Operating Margin"] (take 3 (ds/column-names wide)))))
       (testing ":as-of leaves out what was filed later"
         (is (= ["2022-12-31"]
                (distinct (map str (ds/column (e/ratios "X" :as-of "2023-12-31" :industry :standard)
                                              :end))))))
       (testing "an unknown option throws"
         (is (thrown? clojure.lang.ExceptionInfo (e/ratios "X" :form "8-K")))
         (is (thrown? clojure.lang.ExceptionInfo (e/ratios "X" :view :normalized))))
       (testing "the definitions name every ratio once"
         (let [{:keys [ratios derived averaged]} (e/ratio-definitions)]
           (is (apply distinct? (map :ratio ratios)))
           (is (= ["EBITDA" "Debt" "Net Debt" "Quick Assets"] (map first derived)))
           (is (= ["Total Assets" "Stockholders Equity"] averaged))))))))

(deftest negative-denominator-test
  (with-redefs [company/company-cik (fn [t] t)
                xbrl/get-facts-dataset
                (fn [_ & _]
                  (ds/->dataset
                   [(fact "NetIncomeLoss" "2023-01-01" "2023-12-31" 10.0 "2024-02-15")
                    (fact "StockholdersEquity" nil "2022-12-31" -50.0 "2023-02-15")
                    (fact "StockholdersEquity" nil "2023-12-31" -30.0 "2024-02-15")
                    (fact "LongTermDebtNoncurrent" nil "2023-12-31" 100.0 "2024-02-15")
                    (fact "Assets" nil "2023-12-31" 200.0 "2024-02-15")]))]
    (let [rs (set (map :ratio (ds/rows (ratios/ratios "X" :industry :standard))))]
      (is (not (rs "ROE")) "negative equity")
      (is (not (rs "Debt to Equity")))
      (is (rs "Debt to Assets")))))

(defn- value [rows end ratio]
  (:val (first (filter #(and (= end (:end %)) (= ratio (:ratio %))) rows))))

(deftest last-twelve-months-test
  (let [ten-q (fn [concept start end val filed] (assoc (fact concept start end val filed) :form "10-Q"))
        ;; 2023 by quarter and the first quarter of 2024
        quarters (concat
                  (for [[start end val filed] [["2023-01-01" "2023-03-31" 200.0 "2023-05-01"]
                                               ["2023-01-01" "2023-06-30" 450.0 "2023-08-01"]
                                               ["2023-01-01" "2023-09-30" 740.0 "2023-11-01"]
                                               ["2024-01-01" "2024-03-31" 300.0 "2024-05-01"]]]
                    (ten-q "Revenues" start end val filed))
                  (for [[start end val filed] [["2023-01-01" "2023-03-31" 20.0 "2023-05-01"]
                                               ["2023-01-01" "2023-06-30" 50.0 "2023-08-01"]
                                               ["2023-01-01" "2023-09-30" 80.0 "2023-11-01"]
                                               ["2024-01-01" "2024-03-31" 45.0 "2024-05-01"]]]
                    (ten-q "NetIncomeLoss" start end val filed))
                  [(ten-q "Assets" nil "2023-03-31" 1000.0 "2023-05-01")
                   (ten-q "Assets" nil "2024-03-31" 1200.0 "2024-05-01")])]
    (with-redefs [company/company-cik (fn [t] t)
                  xbrl/get-facts-dataset (fn [_ & _] (ds/->dataset (vec (concat facts quarters))))]
      (let [years (ds/rows (e/ratios "X" :industry :standard))
            rows (ds/rows (e/ratios "X" :form "10-Q" :industry :standard))
            close? (fn [a b] (and b (< (abs (- (double a) (double b))) 1e-9)))]
        (testing "a quarter end sums the last four quarters: 1000 - 200 + 300 of revenue"
          (is (close? (/ (+ 90.0 -20.0 45.0) 1100.0) (value rows "2024-03-31" "Net Margin"))
              "with the restated net income of 2023, the latest version"))
        (testing "the average of the quarter end and the one a year before"
          (is (close? (/ 1100.0 1100.0) (value rows "2024-03-31" "Asset Turnover"))))
        (testing "no twelve months, no ratio"
          (is (nil? (value rows "2023-03-31" "Net Margin"))))
        (testing "the fiscal year ends are those of the 10-K, first-reported"
          (is (close? 0.12 (value rows "2023-12-31" "Net Margin")))
          (is (every? (set rows) years)))
        (is (= ["2024-03-31" "2023-12-31"] (take 2 (distinct (map :end rows)))) "newest first")))))

(deftest opening-balance-test
  (testing "a single item tagged on a day that is no period end does not hide the balance sheet"
    (with-redefs [company/company-cik (fn [t] t)
                  xbrl/get-facts-dataset
                  (fn [_ & _]
                    (ds/->dataset
                     (concat facts
                             ;; the opening equity after a change of accounting rules
                             [(fact "StockholdersEquity" nil "2023-01-01" 390.0 "2024-02-15")
                              (fact "Goodwill" nil "2022-12-30" 5.0 "2024-02-15")])))]
      (let [rows (ds/rows (ratios/ratios "X" :industry :standard))]
        (is (< (abs (- 0.24 (value rows "2023-12-31" "ROE"))) 1e-9))
        (is (< (abs (- 0.12 (value rows "2023-12-31" "ROA"))) 1e-9))))))
