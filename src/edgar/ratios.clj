(ns edgar.ratios
  "Financial ratios per fiscal year, computed from the three statements of
   edgar.financials.

   The statements are those of :view :compustat, so every ratio uses the
   values first reported in the year's own 10-K, not later restatements: the
   ratio of a year is what a reader of that 10-K could compute. Debt comes
   from the rules of that view (\"DLTT (Compustat)\" and \"DLC (Compustat)\"),
   which include lease liabilities.

   A ratio is only there when both of its parts are, and its denominator is
   positive: a return on negative equity or a coverage of no interest says
   nothing."
  (:require [edgar.company :as company]
            [edgar.financials :as financials]
            [edgar.reclass :as reclass]
            [edgar.util :as util]
            [tech.v3.dataset :as ds]))

(def derived-items
  "Line items the ratios need that no statement has, as [label formula] in the
   order they are computed (a later one may use an earlier one). The formulas
   are those of edgar.reclass/eval-formula. The two averages are not formulas:
   they are the mean of the balance at the start and at the end of the fiscal
   year, and are missing for a company's first year."
  [["EBITDA" [:+ "Operating Income" "D&A"]]
   ["Debt" [:+ [:opt "DLTT (Compustat)"] [:opt "DLC (Compustat)"]]]
   ["Net Debt" [:- "Debt" "CHE (Compustat)"]]
   ["Quick Assets" [:- "Current Assets" [:opt "Inventory"]]]])

(def averaged-items
  "Balance sheet items whose average over the fiscal year is a line item of
   its own, \"Average <label>\"."
  ["Total Assets" "Stockholders Equity"])

(def definitions
  "The ratios, in the order of the output: :ratio is the name, :numerator and
   :denominator are line items of the statements (edgar.financials), of
   derived-items, or an \"Average ...\" of averaged-items."
  [{:ratio "Gross Margin" :numerator "Gross Profit" :denominator "Revenue"}
   {:ratio "Operating Margin" :numerator "Operating Income" :denominator "Revenue"}
   {:ratio "EBITDA Margin" :numerator "EBITDA" :denominator "Revenue"}
   {:ratio "Net Margin" :numerator "Net Income" :denominator "Revenue"}
   {:ratio "FCF Margin" :numerator "Free Cash Flow" :denominator "Revenue"}
   {:ratio "Effective Tax Rate" :numerator "Income Tax Expense" :denominator "Pre-Tax Income"}
   {:ratio "ROE" :numerator "Net Income" :denominator "Average Stockholders Equity"}
   {:ratio "ROA" :numerator "Net Income" :denominator "Average Total Assets"}
   {:ratio "Asset Turnover" :numerator "Revenue" :denominator "Average Total Assets"}
   {:ratio "Current Ratio" :numerator "Current Assets" :denominator "Current Liabilities"}
   {:ratio "Quick Ratio" :numerator "Quick Assets" :denominator "Current Liabilities"}
   {:ratio "Debt to Equity" :numerator "Debt" :denominator "Stockholders Equity"}
   {:ratio "Debt to Assets" :numerator "Debt" :denominator "Total Assets"}
   {:ratio "Net Debt to EBITDA" :numerator "Net Debt" :denominator "EBITDA"}
   {:ratio "Interest Coverage" :numerator "Operating Income" :denominator "Interest Expense"}])

(defn- main-unit
  "The unit most of the balance sheet is in: \"USD\" for nearly every filer."
  [balance-rows]
  (or (some->> balance-rows (keep :unit) frequencies seq (apply max-key val) key)
      "USD"))

(defn- by-year-end
  "{end {line-item row}} of the rows in unit; of flows only the twelve-month
   windows count, so a transition period of a few months gives no ratios."
  [rows unit flow?]
  (->> rows
       (filter #(and (= unit (:unit %)) (some? (:val %)) (:line-item %)
                     (or (not flow?) (= 12 (util/duration-months %)))))
       (group-by (comp str :end))
       (into {} (map (fn [[end group]]
                       [end (reduce (fn [m r]
                                      (let [old (m (:line-item r))]
                                        (if (and old (not (util/preferred-observation? r old)))
                                          m
                                          (assoc m (:line-item r) r))))
                                    {} group)])))))

(defn- year-before
  "The balance sheet date one fiscal year before end, among ends (ISO date
   strings): 350 to 380 days earlier, which holds for 52- and 53-week years."
  [ends end]
  (let [t (util/parse-date end)]
    (first (filter #(<= 350 (util/days-between (util/parse-date %) t) 380) ends))))

(defn- with-averages
  [items opening]
  (reduce (fn [m label]
            (let [a (get-in opening [label :val])
                  b (get-in m [label :val])]
              (cond-> m
                (and a b) (assoc (str "Average " label) {:val (/ (+ (double a) (double b)) 2.0)}))))
          items averaged-items))

(defn- with-derived
  [items]
  (reduce (fn [m [label formula]]
            (let [{:keys [val used]} (reclass/eval-formula formula m)]
              (cond-> m
                ;; a formula of optional operands alone gives 0 for a company
                ;; that has none of them: that is no value
                (and val (seq used)) (assoc label {:val val}))))
          items derived-items))

(defn- year-ratios
  [end items]
  (for [{:keys [ratio numerator denominator]} definitions
        :let [n (get-in items [numerator :val])
              d (get-in items [denominator :val])]
        :when (and n d (pos? (double d)))]
    {:end end :ratio ratio :val (/ (double n) (double d)) :numerator n :denominator d}))

(defn ratios
  "Financial ratios of a company per fiscal year, as a long-format dataset
   with the columns :end (fiscal year end), :ratio, :val, :numerator and
   :denominator (the two values the ratio was computed from), newest year
   first. See definitions for the ratios and derived-items for what EBITDA,
   Debt, Net Debt and Quick Assets are.

   Options:
     :shape    - :long (default) or :wide (one row per year, one column per
                 ratio)
     :as-of    - ISO date string: only filings made on or before that day
     :industry - :standard | :bank | :insurance | :reit, as for the income
                 statement (detected from the SIC code when omitted)

   The values are the first-reported ones of the year's 10-K (:view
   :compustat). ROE, ROA and Asset Turnover divide by the average of the
   opening and the closing balance, so they start in the company's second
   year. A ratio whose denominator is zero or negative is left out."
  [ticker-or-cik & {:keys [shape as-of industry]}]
  (let [cik (company/company-cik ticker-or-cik)
        {:keys [income-statement balance-sheet cash-flow]}
        (financials/get-financials cik :form "10-K" :view :compustat :as-of as-of
                                   :industry industry)
        rows #(ds/rows % {:nil-missing? true})
        unit (main-unit (rows balance-sheet))
        balances (by-year-end (rows balance-sheet) unit false)
        flows (merge-with merge
                          (by-year-end (rows income-statement) unit true)
                          (by-year-end (rows cash-flow) unit true))
        ends (sort #(compare %2 %1) (keys flows))
        out (vec (mapcat (fn [end]
                           (-> (merge (balances end) (flows end))
                               (with-averages (balances (year-before (keys balances) end)))
                               with-derived
                               (->> (year-ratios end))))
                         ends))]
    (if (= shape :wide)
      (let [order (into {} (map-indexed (fn [i d] [(:ratio d) i])) definitions)]
        (util/ordered-dataset
         (->> out
              (partition-by :end)
              (map (fn [rs] (into {:end (:end (first rs))} (map (juxt :ratio :val)) rs))))
         [:end]
         #(get order % Long/MAX_VALUE)))
      (util/ordered-dataset out [:end :ratio :val :numerator :denominator]))))
