(ns edgar.ratios
  "Financial ratios per fiscal year, or per quarter over the last twelve
   months, computed from the three statements of edgar.financials.

   The statements are those of :view :reclassified, so every ratio uses the
   values first reported in the year's own 10-K, not later restatements: the
   ratio of a year is what a reader of that 10-K could compute. The quarters
   between are from the 10-Qs, latest version of each value. Debt comes
   from the rules of that view (\"Long-Term Debt (Reclassified)\" and
   \"Current Debt (Reclassified)\"),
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
   ["Debt" [:+ [:opt "Long-Term Debt (Reclassified)"] [:opt "Current Debt (Reclassified)"]]]
   ["Net Debt" [:- "Debt" "Cash and Short-Term Investments (Reclassified)"]]
   ["Quick Assets" [:- "Current Assets" [:opt "Inventory"]]]])

(def averaged-items
  "Balance sheet items whose average over the twelve months is a line item of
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

(defn- opening-balance
  "The value of a balance sheet item twelve months before end: on the date 350
   to 380 days earlier (which holds for 52- and 53-week years) that is nearest
   to a year. A date with total assets, a balance sheet, comes before one
   without: filings tag single items on other days too (equity on January 1
   after a change of accounting rules, an acquisition)."
  [balances label end]
  (let [t (util/parse-date end)]
    (->> (for [[date items] balances
               :let [v (get-in items [label :val])
                     days (util/days-between (util/parse-date date) t)]
               :when (and v (<= 350 days 380))]
           [(if (get items "Total Assets") 0 1) (abs (- (long days) 365)) date v])
         sort first last)))

(defn- with-averages
  [items balances end]
  (reduce (fn [m label]
            (let [a (opening-balance balances label end)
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

(defn- statements
  "The balances and flows of a company by date for one form, as {:balances
   {end {line-item row}} :flows {end {line-item row}}}. The flows of a 10-Q are
   the sums over the twelve months up to its quarter end."
  [cik form as-of industry]
  (let [{:keys [income-statement balance-sheet cash-flow]}
        (financials/get-financials cik :form form :view :reclassified :as-of as-of
                                   :industry industry)
        rows #(ds/rows % {:nil-missing? true})
        flow-rows (if (= form "10-Q")
                    (fn [statement]
                      (for [r (rows statement) :when (some? (:val-ltm r))]
                        (assoc r :val (:val-ltm r))))
                    rows)
        unit (main-unit (rows balance-sheet))
        ltm? (= form "10-Q")]
    {:balances (by-year-end (rows balance-sheet) unit false)
     :flows (merge-with merge
                        (by-year-end (flow-rows income-statement) unit (not ltm?))
                        (by-year-end (flow-rows cash-flow) unit (not ltm?)))}))

(defn ratios
  "Financial ratios of a company per fiscal year, as a long-format dataset
   with the columns :end (end of the period), :ratio, :val, :numerator and
   :denominator (the two values the ratio was computed from), newest first.
   See definitions for the ratios and derived-items for what EBITDA, Debt,
   Net Debt and Quick Assets are.

   Options:
     :form     - \"10-K\" (default): one period per fiscal year; \"10-Q\": one
                 per quarter, income and cash flows summed over the last
                 twelve months
     :shape    - :long (default) or :wide (one row per period, one column per
                 ratio)
     :as-of    - ISO date string: only filings made on or before that day
     :industry - :standard | :bank | :insurance | :reit, as for the income
                 statement (detected from the SIC code when omitted)

   The values of a fiscal year are the first-reported ones of its 10-K (:view
   :reclassified), also with :form \"10-Q\", where the quarters between two
   fiscal year ends come from the 10-Qs, with the latest version of each
   value (use :as-of for what was known on a day). ROE, ROA and Asset
   Turnover divide by the average of the balances at the start and at the end
   of the twelve months, so they start in the company's second year. A ratio
   whose denominator is zero or negative is left out."
  [ticker-or-cik & {:keys [form shape as-of industry]}]
  (let [cik (company/company-cik ticker-or-cik)
        years (statements cik "10-K" as-of industry)
        quarters (when (= form "10-Q") (statements cik "10-Q" as-of industry))
        ;; the 10-K has the last word on a fiscal year end
        balances (merge (:balances quarters) (:balances years))
        flows (merge (:flows quarters) (:flows years))
        out (vec (mapcat (fn [end]
                           (-> (merge (balances end) (flows end))
                               (with-averages balances end)
                               with-derived
                               (->> (year-ratios end))))
                         (sort #(compare %2 %1) (keys flows))))]
    (if (= shape :wide)
      (let [order (into {} (map-indexed (fn [i d] [(:ratio d) i])) definitions)]
        (util/ordered-dataset
         (->> out
              (partition-by :end)
              (map (fn [rs] (into {:end (:end (first rs))} (map (juxt :ratio :val)) rs))))
         [:end]
         #(get order % Long/MAX_VALUE)))
      (util/ordered-dataset out [:end :ratio :val :numerator :denominator]))))
