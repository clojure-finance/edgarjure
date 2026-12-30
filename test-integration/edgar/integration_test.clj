(ns edgar.integration-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [clojure.string :as str]
            [clojure.java.io :as io]
            [babashka.fs :as fs]
            [edgar.core :as core]
            [edgar.api :as e]
            [edgar.company]
            [edgar.download :as download]
            [tech.v3.dataset :as ds]))

;; ---------------------------------------------------------------------------
;; Fixture — set identity once, clear cache, fetch the latest AAPL 10-K once
;; ---------------------------------------------------------------------------

(def ^:dynamic *aapl-10k* nil)

(defn with-identity [f]
  (core/set-identity! "Test User test@example.com")
  (core/clear-cache!)
  (binding [*aapl-10k* (e/filing "AAPL" :form "10-K")]
    (f)))

(use-fixtures :once with-identity)

;; ---------------------------------------------------------------------------
;; Company lookup
;; ---------------------------------------------------------------------------

(deftest cik-lookup-test
  (testing "ticker->CIK returns expected value for AAPL"
    (is (= "0000320193" (e/cik "AAPL"))))
  (testing "CIK input round-trips correctly"
    (is (= "0000320193" (e/cik "0000320193"))))
  (testing "integer CIK input is accepted"
    (is (= "0000320193" (e/cik 320193)))
    (is (= "0000320193" (:cik (e/filing 320193)))))
  (testing "share-class dot tickers resolve like the SEC's dash form"
    (is (= "0001067983" (e/cik "BRK.B"))))
  (testing "multi-class CIK reverse-resolves to the primary share class"
    (is (= "GOOGL" (edgar.company/cik->ticker 1652044))))
  (testing "company-name returns a non-blank string"
    (is (string? (e/company-name "AAPL")))
    (is (not (str/blank? (e/company-name "AAPL"))))))

(deftest company-metadata-test
  (testing "company-metadata returns a map with expected keys"
    (let [m (e/company-metadata "AAPL")]
      (is (map? m))
      (is (contains? m :sic))
      (is (contains? m :fiscal-year-end))
      (is (contains? m :addresses))
      (is (some #{{:name "APPLE COMPUTER INC" :from "1994-01-26" :to "2007-01-04"}} (:former-names m))))))

(deftest search-companies-test
  (testing "search matches current entity names, best match first"
    (let [results (e/search "apple" :limit 5)]
      (is (= {:cik "0000320193" :name "Apple Inc." :tickers ["AAPL"]} (first results)))
      (is (every? #(re-matches #"\d{10}" (:cik %)) results))
      (is (every? #(str/includes? (str/lower-case (:name %)) "apple") results)
          "no companies that merely mention the query in a filing")))
  (testing "search result count respects :limit"
    (let [results (e/search "microsoft" :limit 3)]
      (is (<= (count results) 3)))))

;; ---------------------------------------------------------------------------
;; Filings
;; ---------------------------------------------------------------------------

(deftest filings-test
  (testing "filings returns a non-empty seq for AAPL 10-K"
    (let [fs (e/filings "AAPL" :form "10-K" :limit 3)]
      (is (seq fs))
      (is (every? #(contains? % :accessionNumber) fs))
      (is (every? #(= "10-K" (:form %)) fs))))
  (testing "filings with include-amends? returns a non-empty seq"
    (let [fs (e/filings "AAPL" :form "10-K" :limit 10 :include-amends? true)]
      (is (seq fs))))
  (testing "filings :url field is a string for each result"
    (let [fs (e/filings "AAPL" :form "10-K" :limit 3)]
      (is (every? #(string? (:url %)) fs)))))

(deftest filing-test
  (testing "filing returns a single map with required keys"
    (is (map? *aapl-10k*))
    (is (contains? *aapl-10k* :accessionNumber))
    (is (= "10-K" (:form *aapl-10k*))))
  (testing "filing :n 1 returns a different filing than :n 0"
    (let [f0 (e/filing "AAPL" :form "10-K" :n 0)
          f1 (e/filing "AAPL" :form "10-K" :n 1)]
      (is (not= (:accessionNumber f0) (:accessionNumber f1))))))

(deftest latest-effective-filing-test
  (testing "latest-effective-filing returns a map with accessionNumber"
    (let [f (e/latest-effective-filing "AAPL" :form "10-K")]
      (is (map? f))
      (is (contains? f :accessionNumber)))))

(deftest filing-by-accession-test
  (testing "filing-by-accession round-trips the current AAPL 10-K accession"
    (let [accession (:accessionNumber *aapl-10k*)
          f (e/filing-by-accession accession)]
      (is (map? f))
      (is (= "10-K" (:form f)))
      (is (str/includes? (:accessionNumber f) "320193"))))
  (testing "filing-by-accession includes :filingDate"
    (let [f (e/filing-by-accession (:accessionNumber *aapl-10k*))]
      (is (string? (:filingDate f)))
      (is (re-matches #"\d{4}-\d{2}-\d{2}" (:filingDate f)))))
  (testing "agent-filed accession resolves to the company, and its documents load"
    ;; SBUX 2012 DEF 14A submitted by Donnelley (0001193125) — the agent's
    ;; archive path 404s on the primary document
    (let [f (e/filing-by-accession "0001193125-12-025113")]
      (is (= "0000829224" (:cik f)))
      (is (= [{:name "STARBUCKS CORP" :role "Filer" :cik "0000829224"}] (:filers f)))
      (is (str/includes? (:url f) "/829224/"))
      (is (pos? (count (e/html f)))))))

(deftest filings-dataset-test
  (testing "filings-dataset returns a tech.ml.dataset"
    (let [ds (e/filings-dataset "AAPL" :form "10-K" :limit 5)]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds))))))

(deftest search-filings-test
  (testing "search-filings returns one filing map per accession"
    (let [results (vec (e/search-filings "climate risk" :forms ["10-K"] :limit 120))]
      (is (= 120 (count results)))
      (is (= 120 (count (distinct (map :accessionNumber results)))))
      (is (every? #(re-matches #"\d{10}" (:cik %)) results))
      (is (every? #(str/starts-with? (:url %) "https://www.sec.gov/Archives/edgar/data/") results))))
  (testing "a one-sided date range is applied (EFTS ignores it without both bounds)"
    (let [results (e/search-filings "\"material cybersecurity incident\"" :forms ["8-K"]
                                    :start-date "2026-01-01" :limit 20)]
      (is (seq results))
      (is (every? #(>= (compare (:filingDate %) "2026-01-01") 0) results)))))

(deftest daily-filings-test
  (testing "daily-filings returns one map per filing for a known past date"
    (let [results (vec (e/daily-filings "2026-03-10"))]
      (is (> (count results) 1000))
      (is (= (count results) (count (distinct (map :accessionNumber results)))))
      (is (every? #(re-matches #"\d{10}" (:cik %)) results))))
  (testing ":form is an exact match (8-K excludes 8-K/A)"
    (let [results (e/daily-filings "2026-03-10" :form "8-K")]
      (is (seq results))
      (is (every? #(= "8-K" (:form %)) results))))
  (testing "a weekend has no daily index → empty"
    (is (empty? (e/daily-filings "2026-03-08"))))
  (testing "a refused client gets an exception, not an empty day"
    (binding [core/*identity* "python-requests/2.31"]
      (is (thrown? clojure.lang.ExceptionInfo (doall (e/daily-filings "2026-03-11"))))))
  (testing "daily results load with e/html"
    (is (pos? (count (e/html (first (e/daily-filings "2026-03-10" :form "8-K"))))))))

;; ---------------------------------------------------------------------------
;; Filing content
;; ---------------------------------------------------------------------------

(deftest filing-html-test
  (testing "html returns a non-blank string"
    (let [h (e/html *aapl-10k*)]
      (is (string? h))
      (is (> (count h) 1000))
      (is (str/includes? h "<")))))

(deftest filing-text-test
  (testing "text returns a non-blank string"
    (let [t (e/text *aapl-10k*)]
      (is (string? t))
      (is (> (count t) 1000))))
  (testing "text does not contain <script> or <style> content"
    (let [t (e/text *aapl-10k*)]
      (is (not (str/includes? t "font-size")))
      (is (not (str/includes? t "function()"))))))

(deftest filing-items-test
  (testing "items returns a map with item 7 for a 10-K"
    (let [items (e/items *aapl-10k* :only #{"7"})]
      (is (map? items))
      (is (contains? items "7"))
      (is (> (count (get-in items ["7" :text])) 500))))
  (testing "items result includes :title and :method keys"
    (let [items (e/items *aapl-10k* :only #{"7"})]
      (is (contains? (get items "7") :title))
      (is (contains? (get items "7") :method)))))

(deftest filing-item-single-test
  (testing "item returns a map for a known item id"
    (let [result (e/item *aapl-10k* "7")]
      (is (map? result))
      (is (contains? result :text))
      (is (> (count (:text result)) 500))))
  (testing "item returns nil for a non-existent item id"
    (is (nil? (e/item *aapl-10k* "99")))))

(deftest filing-obj-test
  (testing "obj on Form 4 returns structured insider trade map"
    (let [f4 (e/filing "AAPL" :form "4")
          result (e/obj f4)]
      (is (map? result))
      (is (= "4" (:form result)))
      (is (contains? result :issuer))
      (is (contains? result :reporting-owner))
      (is (seq (:reporting-owners result)))
      (is (contains? result :transactions))))
  (testing "obj on 13F-HR returns holdings dataset"
    (let [f13 (e/filing "GS" :form "13F-HR")
          result (e/obj f13)]
      (is (map? result))
      (is (= "13F-HR" (:form result)))
      (is (re-matches #"\d{4}-\d{2}-\d{2}" (str (:period-of-report result))))
      (is (number? (:table-entry-count result)))
      (is (pos? (or (:table-entry-count result) 0)))
      (is (ds/dataset? (:holdings result)))
      (is (pos? (ds/row-count (:holdings result)))))))

(deftest filing-tables-test
  (testing "tables returns a seq of datasets"
    (let [ts (e/tables *aapl-10k*)]
      (is (seq ts))
      (is (every? ds/dataset? ts))))
  (testing "tables :n 0 returns a single dataset"
    (let [t (e/tables *aapl-10k* :n 0)]
      (is (ds/dataset? t))
      (is (pos? (ds/row-count t)))))
  (testing "tables :min-rows filter reduces result count"
    (let [all (e/tables *aapl-10k*)
          filtered (e/tables *aapl-10k* :min-rows 10)]
      (is (<= (count filtered) (count all))))))

(deftest doc-url-test
  (testing "doc-url builds a valid SEC archives URL"
    (let [url (e/doc-url *aapl-10k* (:primaryDocument *aapl-10k*))]
      (is (string? url))
      (is (str/starts-with? url "https://www.sec.gov/Archives/edgar/data/")))))

(deftest exhibits-test
  (testing "exhibits returns a non-empty seq"
    (is (seq (e/exhibits *aapl-10k*))))
  (testing "each exhibit map has :type and :name keys"
    (let [exs (e/exhibits *aapl-10k*)]
      (is (every? #(contains? % :type) exs))
      (is (every? #(contains? % :name) exs))
      (is (every? #(str/starts-with? (:type %) "EX-") exs)))))

(deftest exhibit-test
  (testing "exhibit returns a map for a known type"
    (is (= "EX-21.1" (:type (e/exhibit *aapl-10k* "EX-21.1")))))
  (testing "exhibit returns nil for a non-existent type"
    (is (nil? (e/exhibit *aapl-10k* "EX-99999")))))

(deftest xbrl-docs-test
  (testing "xbrl-docs returns a seq of XBRL linkbase entries"
    (let [docs (e/xbrl-docs *aapl-10k*)]
      (is (seq docs))
      (is (every? #(contains? % :type) docs))
      (is (some #(str/ends-with? (:name %) ".xsd") docs))
      (is (some #(str/ends-with? (:name %) "_htm.xml") docs)
          "the instance extracted from the inline-XBRL document"))))

(deftest pre-2001-filing-test
  (testing "a 1990s filing lists no primary document; content falls back to the submission text"
    (let [f (first (e/filings "AAPL" :form "10-K" :end-date "1996-12-31"))]
      (is (nil? (:url f)))
      (is (str/includes? (e/text f) "APPLE COMPUTER"))
      (is (= "0000320193-94-000016.txt" (:primaryDocument (e/filing-by-accession "0000320193-94-000016")))))))

(deftest save-test
  (let [tmp (fs/create-temp-dir)]
    (try
      (testing "save! writes the primary document and returns a path"
        (let [path (e/save! *aapl-10k* tmp)]
          (is (string? path))
          (is (.exists (io/file path)))))
      (testing "save-all! writes multiple files and returns seq of paths"
        (let [paths (e/save-all! *aapl-10k* tmp)]
          (is (< 1 (count paths)))
          (is (every? #(.exists (io/file %)) paths))))
      (finally (fs/delete-tree tmp)))))

;; ---------------------------------------------------------------------------
;; XBRL facts
;; ---------------------------------------------------------------------------

(deftest facts-test
  (testing "facts returns a dataset with expected columns"
    (let [ds (e/facts "AAPL" :concept "Assets" :form "10-K")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :val))
      (is (contains? (set (ds/column-names ds)) :end))
      (is (contains? (set (ds/column-names ds)) :label))))
  (testing "facts :concept accepts a collection"
    (let [ds (e/facts "AAPL" :concept ["Assets" "NetIncomeLoss"] :form "10-K")]
      (is (ds/dataset? ds))
      (is (= #{"Assets" "NetIncomeLoss"} (set (ds/column ds :concept)))))))

(deftest concepts-test
  (testing "concepts returns a dataset with expected columns"
    (let [ds (e/concepts "AAPL")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :concept))
      (is (contains? (set (ds/column-names ds)) :label)))))

(deftest frame-test
  (testing "frame returns a cross-sectional dataset"
    (let [ds (e/frame "Assets" "CY2023Q4I")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :val))
      (is (contains? (set (ds/column-names ds)) :cik))))
  (testing "frame rows are properly keyed against the REAL response format"
    ;; Regression for the fixture-drift bug: the old parser produced rows
    ;; where every cell was a misaligned MapEntry.
    (let [ds (e/frame "Assets" "CY2023Q4I")
          row (first (ds/rows ds))]
      (is (number? (:val row)) ":val must be numeric, not a MapEntry")
      (is (string? (:entityName row)))
      (is (re-matches #"\d{10}" (:cik row)) ":cik must be a zero-padded string")))
  (testing "frame is sorted by :val descending"
    (let [vs (vec (take 100 (ds/column (e/frame "Assets" "CY2023Q4I") :val)))]
      (is (every? true? (map >= vs (rest vs))))))
  (testing "frame :unit shares works for share count concepts"
    (let [ds (e/frame "SharesOutstanding" "CY2023Q4I" :unit "shares")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds))))))

(deftest quarterly-index-live-test
  ;; Regression for the fixture-drift bug: company.idx pipe-parsing returned
  ;; 0 rows for every quarter while the offline tests stayed green.
  (testing "e/quarterly-index parses a real quarter (master.idx)"
    (let [idx (e/quarterly-index 2024 1)
          row (first idx)]
      (is (> (count idx) 100000) "a real quarter has hundreds of thousands of filings")
      (is (re-matches #"\d{10}" (:cik row)))
      (is (re-matches #"\d{4}-\d{2}-\d{2}" (:date-filed row)))
      (is (str/starts-with? (:filename row) "edgar/data/"))))
  (testing ":form is an exact match (a small 1994 quarter, not a second 2024 download)"
    (let [idx (e/quarterly-index 1994 1 :form "10-K")]
      (is (seq idx))
      (is (every? #(= "10-K" (:form-type %)) idx)))))

;; ---------------------------------------------------------------------------
;; Financial statements
;; ---------------------------------------------------------------------------

(deftest income-statement-test
  (testing "income statement returns a non-empty dataset"
    (let [ds (e/income "AAPL")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))))
  (testing "income statement :shape :wide returns a dataset with period column"
    (let [ds (e/income "AAPL" :shape :wide)]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :end))))
  (testing ":as-of returns fewer or equal rows than default"
    (let [full (e/income "AAPL")
          pit (e/income "AAPL" :as-of "2020-01-01")]
      (is (<= (ds/row-count pit) (ds/row-count full))))))

(deftest balance-sheet-test
  (testing "balance sheet returns a non-empty dataset"
    (let [ds (e/balance "AAPL")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))))
  (testing "balance sheet :shape :wide returns a dataset with period column"
    (let [ds (e/balance "AAPL" :shape :wide)]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :end))))
  (testing "balance sheet :as-of restricts results"
    (let [full (e/balance "AAPL")
          pit (e/balance "AAPL" :as-of "2020-01-01")]
      (is (<= (ds/row-count pit) (ds/row-count full))))))

(deftest cashflow-test
  (testing "cash flow returns a non-empty dataset"
    (let [ds (e/cashflow "AAPL")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))))
  (testing "cash flow :shape :wide returns a dataset with period column"
    (let [ds (e/cashflow "AAPL" :shape :wide)]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :end)))))

(deftest financials-combined-test
  (testing "financials returns map with all three statements"
    (let [result (e/financials "AAPL")]
      (is (map? result))
      (is (ds/dataset? (:income result)))
      (is (ds/dataset? (:balance result)))
      (is (ds/dataset? (:cashflow result)))
      (is (pos? (ds/row-count (:income result))))
      (is (pos? (ds/row-count (:balance result))))
      (is (pos? (ds/row-count (:cashflow result))))))
  (testing "financials :shape :wide returns wide datasets"
    (let [result (e/financials "AAPL" :shape :wide)]
      (is (contains? (set (ds/column-names (:income result))) :end))
      (is (contains? (set (ds/column-names (:balance result))) :end))))
  (testing "financials :as-of restricts all three statements"
    (let [full (e/financials "AAPL")
          pit (e/financials "AAPL" :as-of "2020-01-01")]
      (is (<= (ds/row-count (:income pit)) (ds/row-count (:income full))))
      (is (<= (ds/row-count (:balance pit)) (ds/row-count (:balance full)))))))

(deftest quarterly-ltm-live-test
  ;; Regression for the fy/fp collision bug: val-q produced negative revenue
  ;; and val-ltm was nil for 100% of rows.
  (let [q (e/income "AAPL" :form "10-Q")
        rows (ds/rows q {:nil-missing? true})]
    (testing "10-Q income has :duration-months, :val-q and :val-ltm columns"
      (let [cols (set (ds/column-names q))]
        (is (contains? cols :duration-months))
        (is (contains? cols :val-q))
        (is (contains? cols :val-ltm))))
    (testing "a substantial share of rows have non-nil :val-ltm"
      (let [n (count rows)
            ltm (count (remove nil? (map :val-ltm rows)))]
        (is (> ltm (* 0.5 n))
            "LTM must be computable for most rows (10-K Q4 blending)")))
    (testing "quarterly revenue is never negative (the old failure mode)"
      (let [rev-q (->> rows
                       (filter #(= "Revenue" (:line-item %)))
                       (keep :val-q))]
        (is (seq rev-q))
        (is (every? pos? rev-q))))))

(deftest statement-views-live-test
  (testing ":as-reported returns raw rows without :line-item/:method"
    (let [ds (e/income "AAPL" :view :as-reported)
          cols (set (ds/column-names ds))]
      (is (pos? (ds/row-count ds)))
      (is (not (contains? cols :line-item)))
      (is (not (contains? cols :method)))))
  (testing ":standardized derives Gross Profit where the filer stopped tagging it"
    ;; AMZN tagged GrossProfit directly through 2009 and never since — so the
    ;; standardized view must contain BOTH direct (old) and derived (recent)
    ;; rows, with reported values always winning over the identity.
    (let [rows (ds/rows (e/income "AMZN" :view :standardized) {:nil-missing? true})
          gp (filter #(= "Gross Profit" (:line-item %)) rows)
          derived (filter #(= :derived (:method %)) gp)
          latest (last (sort-by (comp str :end) gp))]
      (is (seq gp))
      (is (seq derived) "recent periods must be imputed")
      (is (= :derived (:method latest)) "the most recent period is derived")
      (is (every? #(= ["Revenue" "Cost of Revenue"] (:derived-from %)) derived))
      (is (every? #(nil? (:derived-from %))
                  (filter #(= :direct (:method %)) gp))
          "directly reported rows keep :direct provenance and win over the identity")))
  (testing ":standardized cash flow includes derived Free Cash Flow"
    (let [rows (ds/rows (e/cashflow "AAPL" :view :standardized) {:nil-missing? true})]
      (is (some #(= "Free Cash Flow" (:line-item %)) rows)))))

(deftest industry-routing-live-test
  (testing "JPM auto-routes to bank chains"
    (let [items (set (ds/column (e/income "JPM") :line-item))]
      (is (contains? items "Net Interest Income"))
      (is (contains? items "Noninterest Income"))))
  (testing ":industry :standard forces generic chains"
    (let [items (set (ds/column (e/income "JPM" :industry :standard) :line-item))]
      (is (not (contains? items "Net Interest Income"))))))

(deftest unmapped-concepts-live-test
  (testing "statement calls populate the unmapped-concept registry"
    (e/clear-unmapped-concepts!)
    (e/income "AAPL")
    (let [reg (e/unmapped-concepts)]
      (is (map? reg))
      (is (seq reg) "AAPL facts contain many concepts outside the chains"))
    (e/clear-unmapped-concepts!)))

;; ---------------------------------------------------------------------------
;; Panel datasets
;; ---------------------------------------------------------------------------

(deftest panel-test
  (testing "panel returns a combined dataset with :ticker column"
    (let [ds (e/panel ["AAPL" "MSFT"] :concept "Assets" :form "10-K")]
      (is (ds/dataset? ds))
      (is (pos? (ds/row-count ds)))
      (is (contains? (set (ds/column-names ds)) :ticker))))
  (testing "panel :as-of restricts to point-in-time data"
    (let [full (e/panel ["AAPL" "MSFT"] :concept "Assets" :form "10-K")
          pit (e/panel ["AAPL" "MSFT"] :concept "Assets" :form "10-K" :as-of "2020-01-01")]
      (is (<= (ds/row-count pit) (ds/row-count full))))))

(deftest pivot-test
  (testing "pivot converts long facts dataset to wide format"
    (let [long-ds (e/facts "AAPL" :concept ["Assets" "Liabilities"] :form "10-K")
          wide-ds (e/pivot long-ds)]
      (is (ds/dataset? wide-ds))
      (is (pos? (ds/row-count wide-ds))))))

(deftest as-of-after-amendment-test
  (testing "AAPL FY2009 revenue, restated by the 10-K/A of 2010-01-25"
    (let [revenue (fn [as-of]
                    (->> (ds/rows (e/income "AAPL" :as-of as-of) {:nil-missing? true})
                         (filter #(and (= "Revenue" (:line-item %)) (= 12 (:duration-months %))
                                       (= "2009-09-26" (str (:end %)))))
                         (map :val)))]
      (is (= [36537000000] (map long (revenue "2010-01-24"))))
      (is (= [42905000000] (map long (revenue "2010-02-01")))))))

;; ---------------------------------------------------------------------------
;; Options added after 0.5.12
;; ---------------------------------------------------------------------------

(deftest facts-period-live-test
  (testing ":start-date and :end-date bound the end of the period, :limit the rows"
    (let [d (e/facts "AAPL" :concept "Assets" :form "10-K"
                     :start-date "2020-01-01" :end-date "2023-12-31")
          ends (map str (ds/column d :end))]
      (is (seq ends))
      (is (every? #(<= (compare "2020-01-01" %) 0) ends))
      (is (every? #(<= (compare % "2023-12-31") 0) ends))
      (is (= (reverse (sort ends)) ends)))
    (is (= 3 (ds/row-count (e/facts "AAPL" :concept "Assets" :form "10-K" :limit 3)))))
  (testing "e/panel takes the dates too"
    (let [d (e/panel ["AAPL" "MSFT"] :concept "Assets" :start-date "2022-01-01")]
      (is (= #{"AAPL" "MSFT"} (set (ds/column d :ticker))))
      (is (every? #(<= (compare "2022-01-01" (str %)) 0) (ds/column d :end))))))

;; ---------------------------------------------------------------------------
;; edgar.download
;; ---------------------------------------------------------------------------

(deftest download-filings-live-test
  (let [tmp (str (fs/create-temp-dir))]
    (try
      (testing "primary documents of the latest two 8-Ks"
        (let [results (download/download-filings! "AAPL" tmp :form "8-K" :limit 2)]
          (is (= [:ok :ok] (map :status results)))
          (doseq [{:keys [path]} results]
            (is (fs/exists? path))
            (is (pos? (fs/size path))))
          (is (= 2 (count (distinct (map :path results)))))
          (testing ":skip-existing? leaves them alone"
            (let [again (download/download-filings! "AAPL" tmp :form "8-K" :limit 2 :skip-existing? true)]
              (is (= [:skipped :skipped] (map :status again)))
              (is (every? :accession-number again))))))
      (testing ":download-all? saves every document of the filing"
        (let [[r :as results] (download/download-filings! "AAPL" tmp :form "8-K" :limit 1 :download-all? true)]
          (is (= 1 (count results)))
          (is (= :ok (:status r)))
          (is (< 1 (count (:paths r))))
          (is (every? fs/exists? (:paths r)))
          (is (= [:skipped]
                 (map :status (download/download-filings! "AAPL" tmp :form "8-K" :limit 1
                                                          :download-all? true :skip-existing? true))))))
      (testing "an unknown ticker is one error, not an exception"
        (let [[r :as results] (download/download-filings! "NOSUCHTICKERXYZ" tmp :form "8-K" :limit 1)]
          (is (= 1 (count results)))
          (is (= :error (:status r)))
          (is (string? (:message r)))))
      (finally (fs/delete-tree tmp)))))

(deftest download-batch-live-test
  (let [tmp (str (fs/create-temp-dir))]
    (try
      (let [results (download/download-batch! ["AAPL" "MSFT" "NOSUCHTICKERXYZ"] tmp
                                              :form "8-K" :limit 1 :parallelism 2)]
        (is (= #{"AAPL" "MSFT" "NOSUCHTICKERXYZ"} (set (keys results))))
        (is (= [:ok] (map :status (results "AAPL"))))
        (is (= [:ok] (map :status (results "MSFT"))))
        (is (= [:error] (map :status (results "NOSUCHTICKERXYZ"))))
        (is (fs/exists? (:path (first (results "MSFT")))))
        (is (not= (:path (first (results "AAPL"))) (:path (first (results "MSFT"))))))
      (finally (fs/delete-tree tmp)))))

(deftest download-index-live-test
  (let [tmp (str (fs/create-temp-dir))]
    (try
      (testing "one small quarter of the master index"
        (let [[r :as results] (download/download-index! 1994 1994 tmp :type "master" :quarters [1])]
          (is (= 1 (count results)))
          (is (= :ok (:status r)))
          (is (str/ends-with? (:path r) "1994/QTR1/master.idx"))
          (is (str/includes? (slurp (:path r)) "CIK|Company Name|Form Type|Date Filed|Filename"))))
      (testing "a quarter that does not exist is an error envelope"
        (let [[r] (download/download-index! 1990 1990 tmp :type "master" :quarters [1])]
          (is (= :error (:status r)))
          (is (= "1990/QTR1" (:accession-number r)))))
      (finally (fs/delete-tree tmp)))))

;; ---------------------------------------------------------------------------
;; Ratios, quarters of the reclassified view, items by the links of the contents
;; ---------------------------------------------------------------------------

(deftest ratios-live-test
  (let [rows (ds/rows (e/ratios "AAPL") {:nil-missing? true})
        fy25 (into {} (map (juxt :ratio identity)) (filter #(= "2025-09-27" (str (:end %))) rows))]
    (testing "Apple, fiscal 2025, as its 10-K reported it"
      (is (= [1.95201E11 4.16161E11] ((juxt :numerator :denominator) (fy25 "Gross Margin"))))
      (is (< 0.468 (:val (fy25 "Gross Margin")) 0.470))
      (is (< 1.5 (:val (fy25 "ROE")) 1.9) "net income over the average of two year-ends")
      (is (< 0.8 (:val (fy25 "Current Ratio")) 1.0)))
    (testing "wide: a row per year, ratios as columns"
      (let [wide (e/ratios "AAPL" :shape :wide)]
        (is (= :end (first (ds/column-names wide))))
        (is (some #{"Debt to Equity"} (ds/column-names wide)))
        (is (< 10 (ds/row-count wide)))))))

(deftest reclassified-quarters-live-test
  (testing "the second and third quarter have their own D&A, so D&A and cost of revenue are there"
    (let [rows (ds/rows (e/income "AAPL" :form "10-Q" :view :reclassified) {:nil-missing? true})
          row (fn [li months] (first (filter #(and (= li (:line-item %)) (= "2025-06-28" (str (:end %)))
                                                   (= months (:duration-months %)))
                                             rows)))]
      (doseq [li ["D&A (Reclassified)" "Cost of Revenue (Reclassified)" "Gross Profit (Reclassified)" "Operating Income before D&A (Reclassified)"]]
        (is (some? (:val (row li 3))) li)
        (is (= (:val (row li 3)) (:val-q (row li 9))) li)))))

(deftest contents-links-live-test
  (testing "Honeywell's 10-K for 2025: sections in its own order, found by the links of the contents"
    (let [items (e/items (e/filing-by-accession "0000773840-26-000013") :only #{"1A" "1B" "2"})]
      (is (= :contents-links (:method (items "1A"))))
      (is (str/starts-with? (:text (items "1A")) "Our business, operating results"))
      (is (< 50000 (count (:text (items "1A")))))
      (is (= "None." (:text (items "1B"))))
      (is (str/starts-with? (:text (items "2")) "We have approximately")))))

(deftest fund-live-test
  (testing "a fund by ticker, and its latest portfolio"
    (is (= {:cik "0000036405" :series-id "S000002839" :class-id "C000092055" :ticker "VOO"}
           (dissoc (e/fund "VOO") :classes)))
    (is (some #{"VFINX"} (map :ticker (:classes (e/fund "S000002839")))))
    (is (nil? (e/fund "AAPL")))
    (let [fs (e/fund-filings "VOO" :form "NPORT-P" :start-date "2024-01-01")
          {:keys [series net-assets holdings monthly-returns total-value]} (e/obj (first fs))]
      (is (<= 8 (count fs)))
      (is (every? #(= "NPORT-P" (:form %)) fs))
      (is (= "S000002839" (:id series)))
      (is (< 450 (ds/row-count holdings) 600))
      (is (< 0.95 (/ total-value net-assets) 1.05))
      (is (some #{"US0378331005"} (ds/column holdings :isin)) "Apple")
      (is (= 3 (count (:returns (first monthly-returns)))))))
  (testing "a unit trust is a company to the SEC"
    (is (nil? (e/fund "SPY")))
    (is (seq (e/filings "SPY" :form "NPORT-P" :limit 1)))))

(deftest form-d-live-test
  (let [r (e/obj (e/filing-by-accession "0002163917-26-000002"))]
    (is (= ["D" "0002163917" ["0002163908"] 400000000 "Private Equity Fund"]
           ((juxt :form (comp :cik :issuer) #(mapv :cik (:co-issuers %)) :total-offering :fund-type) r)))))

(deftest exec-comp-live-test
  (testing "current proxy statements in different layouts"
    (doseq [ticker ["AAPL" "MSFT" "KO" "JPM" "DAL"]]
      (let [d (e/exec-comp (e/filing ticker :form "DEF 14A"))
            rs (some-> d (ds/rows {:nil-missing? true}))]
        (is (<= 9 (count rs)) ticker)
        (is (every? :name rs) ticker)
        (is (<= 5 (count (distinct (map :name rs)))) ticker)
        (is (<= 0.9 (/ (count (filter :adds-up? rs)) (double (max 1 (count rs))))) ticker)))))

(deftest ltm-ratios-live-test
  (let [value (fn [d] (into {} (map (juxt (juxt :end :ratio) :val)) (ds/rows d)))
        years (value (e/ratios "MSFT"))
        quarters (value (e/ratios "MSFT" :form "10-Q"))
        ends #(count (distinct (map first (keys %))))]
    (testing "about four periods per year, the fiscal year ends unchanged"
      (is (< (* 3 (ends years)) (ends quarters)))
      (is (every? (fn [[k v]] (= v (quarters k))) years)))
    (is (< 0.6 (quarters ["2024-12-31" "Gross Margin"]) 0.75))))

(deftest foreign-filers-live-test
  (let [year (fn [d end] (first (filter #(= end (:end %)) (ds/rows d {:nil-missing? true}))))]
    (testing "IFRS on Form 20-F, in the company's own currency"
      (let [tsm (year (e/income "TSM" :shape :wide) "2024-12-31")]
        (is (< 2.8e12 (tsm "Revenue") 3.0e12) "New Taiwan dollars")
        (is (< 8.0e10 (tsm "Revenue (USD)") 9.5e10) "the translation is a column of its own")
        (is (< 1.1e12 (tsm "Net Income") 1.2e12)))
      (let [sap (year (e/balance "SAP" :shape :wide :view :reclassified) "2024-12-31")]
        (is (== (sap "Total Assets") (sap "Total Liabilities and Equity")))
        (is (< 7.0e10 (sap "Total Assets") 7.8e10))
        (is (< (sap "Long-Term Debt") (sap "Long-Term Debt (Reclassified)")) "with the leases of IFRS 16")))
    (testing "the forms by name give the same statement"
      (is (= (ds/rows (e/income "SAP")) (ds/rows (e/income "SAP" :form "20-F")))))
    (testing "US GAAP on Form 20-F"
      (is (< 9.0e11 ((year (e/income "BABA" :shape :wide) "2025-03-31") "Revenue") 1.1e12)))
    (testing "a bank on Form 40-F gets bank lines"
      (let [ry (year (e/income "RY" :shape :wide) "2024-10-31")]
        (is (< 9.0e10 (ry "Interest Income") 1.2e11))
        (is (< 1.5e10 (ry "Net Income") 1.7e10))))
    (testing "one statement over a change of accounting standard"
      (let [rows (filter #(= "Revenue" (:line-item %)) (ds/rows (e/income "TM") {:nil-missing? true}))
            taxonomy-of (fn [end] (:taxonomy (first (filter #(and (= end (:end %)) (= "JPY" (:unit %))) rows))))]
        (is (= "us-gaap" (taxonomy-of "2019-03-31")))
        (is (= "ifrs-full" (taxonomy-of "2023-03-31")))))
    (testing "ratios, and a panel of a domestic and a foreign company"
      (let [margin (into {} (map (juxt (juxt :end :ratio) :val)) (ds/rows (e/ratios "NVO")))]
        (is (< 0.8 (margin ["2024-12-31" "Gross Margin"]) 0.9)))
      (is (= #{"AAPL" "TSM"}
             (set (ds/column (e/panel ["AAPL" "TSM"] :concept "Assets" :start-date "2023-01-01") :ticker)))))))

(deftest filing-facts-live-test
  (let [facts (e/filing-facts *aapl-10k*)
        rows (ds/rows facts {:nil-missing? true})
        year (:reportDate *aapl-10k*)
        revenue (filter #(and (= "RevenueFromContractWithCustomerExcludingAssessedTax" (:concept %))
                              (= year (:end %)))
                        rows)
        total (:val (first (filter (comp empty? :dimensions) revenue)))
        by-axis (fn [axis] (keep #(when (get (:dimensions %) axis) (:val %)) revenue))]
    (is (< 800 (count rows)))
    (testing "the totals are those of the company-facts endpoint"
      (let [fact (first (ds/rows (e/facts "AAPL" :concept "Assets" :form "10-K" :limit 1)))]
        (is (some #(and (= "Assets" (:concept %)) (empty? (:dimensions %))
                        (= (:end fact) (:end %)) (== (:val fact) (:val %)))
                  rows))))
    (testing "the segments add up to the total"
      (is (< 3.5e11 total))
      (is (<= 4 (count (by-axis "us-gaap:StatementBusinessSegmentsAxis"))))
      (is (== total (reduce + (by-axis "us-gaap:StatementBusinessSegmentsAxis")))))
    (testing "the company's own tags and the cover page"
      (is (some #(= "aapl" (:taxonomy %)) rows))
      (is (= ["Apple Inc."] (map :text (filter #(= "EntityRegistrantName" (:concept %)) rows)))))
    (testing "options"
      (is (every? (comp empty? :dimensions)
                  (ds/rows (e/filing-facts *aapl-10k* :dimensions? false) {:nil-missing? true})))
      (is (< (count rows) (ds/row-count (e/filing-facts *aapl-10k* :text-blocks? true)))))
    (testing "an instance exhibit of 2010, a filing without XBRL"
      (let [old (first (e/filings "MSFT" :form "10-K" :start-date "2010-01-01" :end-date "2010-12-31"))]
        (is (< 1000 (ds/row-count (e/filing-facts old)))))
      (let [older (first (e/filings "AAPL" :form "10-K" :start-date "2005-01-01" :end-date "2005-12-31"))]
        (is (zero? (ds/row-count (e/filing-facts older))))))))

(deftest pay-vs-performance-live-test
  (doseq [ticker ["AAPL" "MSFT" "KO" "JPM"]]
    (let [rows (ds/rows (e/pay-vs-performance (e/filing ticker :form "DEF 14A")) {:nil-missing? true})]
      (is (<= 3 (count rows) 10) ticker)
      (is (every? #(and (pos? (:peo-total %)) (:peo-actually-paid %) (pos? (:tsr %)) (:net-income %))
                  rows)
          ticker)
      ;; Microsoft tags no name
      (when (= "AAPL" ticker)
        (is (every? :peo rows)))))
  (testing "a proxy statement from before the rule has no such table"
    (is (zero? (ds/row-count
                (e/pay-vs-performance
                 (first (e/filings "AAPL" :form "DEF 14A" :start-date "2015-01-01" :end-date "2015-12-31"))))))))
