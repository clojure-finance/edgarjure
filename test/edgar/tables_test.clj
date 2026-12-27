(ns edgar.tables-test
  (:require [clojure.test :refer [deftest is testing]]
            [edgar.tables :as tables]
            [edgar.filing]
            [hickory.core :as hickory]
            [hickory.select :as sel]
            [tech.v3.dataset :as ds]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;;; ---------------------------------------------------------------------------
;;; parse-number
;;; ---------------------------------------------------------------------------

(deftest parse-number-test
  (let [f #'edgar.tables/parse-number]
    (testing "plain integer"
      (is (= 1234 (f "1234"))))
    (testing "comma-separated integer"
      (is (= 1234567 (f "1,234,567"))))
    (testing "decimal number"
      (is (= 3.14 (f "3.14"))))
    (testing "dollar prefix stripped"
      (is (= 500 (f "$500"))))
    (testing "percent suffix stripped"
      (is (= 12 (f "12%"))))
    (testing "parentheses mean negative"
      (is (= -100 (f "(100)"))))
    (testing "negative decimal in parens"
      (is (= -1.5 (f "(1.5)"))))
    (testing "blank string returns nil"
      (is (nil? (f ""))))
    (testing "nil returns nil"
      (is (nil? (f nil))))
    (testing "non-numeric string returns nil"
      (is (nil? (f "n/a"))))
    (testing "dash-only returns nil"
      (is (nil? (f "—"))))
    (testing "regular space as thousand separator is parsed (u00A0 normalised upstream by cell-text)"
      (is (= 1234 (f "1 234"))))
    (testing "merged fragments: negative percentage, negative dollar amount"
      (is (= -4 (f "(4)%")))
      (is (= -1234 (f "$(1,234)"))))
    (testing "Unicode minus sign"
      (is (= -5 (f "\u22125"))))
    (testing "strings Double/parseDouble would accept are not numbers"
      (is (nil? (f "1.5d")))
      (is (nil? (f "NaN")))
      (is (nil? (f "1e5"))))
    (testing "two space-joined tokens are not one number (merged amount + % pair)"
      (is (nil? (f "48,758 48")))
      (is (nil? (f "$48,758 48%")))
      (is (nil? (f "67,681 53")))
      (is (nil? (f "138,785 48 %")))
      (is (nil? (f "2025 2026"))))))

;;; ---------------------------------------------------------------------------
;;; cell-text
;;; ---------------------------------------------------------------------------

(deftest cell-text-comment-test
  (testing "a comment is not text"
    (is (= "Net sales"
           (#'edgar.tables/cell-text {:type :element :tag :td
                                      :content [{:type :comment :content ["EFPlaceholder"]} "Net sales"]})))))

;;; ---------------------------------------------------------------------------
;;; infer-column
;;; ---------------------------------------------------------------------------

(deftest infer-column-test
  (let [f #'edgar.tables/infer-column]
    (testing "all-integer cells → Long vector"
      (let [result (f ["1" "2" "3"])]
        (is (every? #(instance? Long %) result))))
    (testing "mixed integer and decimal → all-numeric vector (Long or Double per cell)"
      (let [result (f ["1" "2.5" "3"])]
        (is (every? number? result))
        (is (= 2.5 (second result)))))
    (testing "non-numeric cells → String vector (passthrough)"
      (let [result (f ["foo" "bar" "baz"])]
        (is (= ["foo" "bar" "baz"] result))))
    (testing "mixed numeric and non-numeric → String vector"
      (let [result (f ["100" "n/a" "200"])]
        (is (= ["100" "n/a" "200"] result))))
    (testing "dash placeholders do not make a numeric column a string column"
      (is (= [10 nil -6 nil nil] (f ["10" "—" "(6)" "$—" ""])))
      (is (= [1 nil 2] (f ["1" "–" "2"]))))
    (testing "a column of nothing but dashes stays strings"
      (is (= ["—" "—"] (f ["—" "—"]))))))

(deftest infer-column-blank-cells-test
  (let [f #'edgar.tables/infer-column]
    (testing "blank cell in otherwise numeric column produces nil, not string fallback"
      (let [result (f ["100" "" "300"])]
        (is (= 3 (count result)))
        (is (= 100 (first result)))
        (is (nil? (second result)))
        (is (= 300 (nth result 2)))))
    (testing "all-blank column stays as strings (no data to infer from)"
      (let [result (f ["" "" ""])]
        (is (= ["" "" ""] result))))
    (testing "single blank in double column keeps doubles elsewhere"
      (let [result (f ["1.5" "" "3.5"])]
        (is (nil? (second result)))
        (is (every? #(or (nil? %) (double? %)) result))))))

;;; ---------------------------------------------------------------------------
;;; layout-table?
;;; ---------------------------------------------------------------------------

(deftest layout-table-test
  (let [f #'edgar.tables/layout-table?]
    (testing "a single single-cell row is a layout table"
      (is (f [["only one row"]])))
    (testing "a single multi-cell data row is data (row count is :min-rows' job)"
      (is (not (f [["Revenue" "100"]]))))
    (testing "all single-cell rows is a layout table"
      (is (f [["a"] ["b"] ["c"]])))
    (testing "table with multi-cell rows is not a layout table"
      (is (not (f [["a" "b"] ["1" "2"] ["3" "4"]]))))
    (testing "empty rows is a layout table"
      (is (f [])))
    (testing "rows with one populated cell and one blank are still single-cell (layout)"
      ;; ["a" ""] has 1 non-blank cell → layout
      (is (f [["a" ""] ["b" ""]])))
    (testing "rows with 2+ non-blank cells are not layout even if blanks present"
      ;; ["a" "" "b"] has 2 non-blank cells → not layout
      (is (not (f [["a" "" "b"] ["1" "" "2"]]))))))

;;; ---------------------------------------------------------------------------
;;; Row layout — the cells of a single tr on the grid; blanks preserved for
;;; column alignment
;;; ---------------------------------------------------------------------------

(defn- row-cells [tr] (:cells (#'edgar.tables/layout-row tr {})))

(deftest row-cells-preserves-blanks-test
  (let [f row-cells]
    (testing "blank cells are preserved (not filtered out)"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {} :content ["A"]}
                          {:type :element :tag :td :attrs {} :content [""]}
                          {:type :element :tag :td :attrs {} :content ["B"]}]}
            result (f tr)]
        (is (= ["A" "" "B"] result) "all three cells returned including blank")))
    (testing "fully empty row returns vector of blank strings (one per cell)"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {} :content [""]}
                          {:type :element :tag :td :attrs {} :content [""]}]}
            result (f tr)]
        (is (= 2 (count result)))
        (is (every? str/blank? result))))
    (testing "no cells returns empty vector"
      (let [tr {:type :element :tag :tr :attrs {} :content []}]
        (is (= [] (f tr)))))))

;;; ---------------------------------------------------------------------------
;;; matrix->dataset
;;; ---------------------------------------------------------------------------

(deftest matrix->dataset-test
  (let [f #'edgar.tables/matrix->dataset
        rows [["Company" "Revenue" "Net Income"]
              ["AAPL" "394,328" "99,803"]
              ["MSFT" "211,915" "72,738"]]
        ds (f rows 0)]
    (testing "returns a dataset"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset ds)))
    (testing "column count equals header length"
      (is (= 3 (ds/column-count ds))))
    (testing "row count equals data rows"
      (is (= 2 (ds/row-count ds))))
    (testing "column names match header"
      (let [cols (set (map name (ds/column-names ds)))]
        (is (contains? cols "Company"))
        (is (contains? cols "Revenue"))
        (is (contains? cols "Net Income"))))
    (testing "numeric columns are inferred"
      (let [cols (ds/column-names ds)
            rev-col (ds/column ds (first (filter #(= "Revenue" (name %)) cols)))]
        (is (every? number? rev-col)))))
  (testing "returns nil when fewer than 2 rows"
    (is (nil? (#'edgar.tables/matrix->dataset [["Header"]] 0)))))

(deftest matrix->dataset-dedup-column-names-test
  (let [f #'edgar.tables/matrix->dataset]
    (testing "duplicate column names are suffixed"
      (is (= ["Name" "Name_1" "Value"]
             (ds/column-names (f [["Name" "Name" "Value"] ["A" "B" "1"] ["C" "D" "2"]] 0)))))
    (testing "a suffixed name never collides with a later literal header"
      (is (= ["Name" "Name_1" "Name_1_1"]
             (ds/column-names (f [["Name" "Name" "Name_1"] ["A" "B" "C"]] 0)))))))

(deftest matrix->dataset-column-order-test
  ;; Regression: columns were collected in a hash map, which scrambles the
  ;; order once a table has more than 8 columns.
  (let [header (into ["" "Label"] (map #(str "FY" %) (range 2015 2027)))
        row (into ["" "Net sales"] (map str (range 12)))
        d (#'edgar.tables/matrix->dataset [header row row] 14)]
    (testing "column order matches the table, left to right"
      (is (= (into ["col_0" "Label"] (map #(str "FY" %) (range 2015 2027)))
             (ds/column-names d))))
    (testing "values stay under their own header"
      (is (= [0 0] (vec (ds/column d "FY2015"))))
      (is (= [11 11] (vec (ds/column d "FY2026")))))
    (testing "dataset name is kept"
      (is (= "table-14" (ds/dataset-name d))))))

;;; ---------------------------------------------------------------------------
;;; cell-text and row-cells — unit tests using inline hickory nodes
;;; ---------------------------------------------------------------------------

(deftest cell-text-test
  (let [f #'edgar.tables/cell-text]
    (testing "extracts text from a simple td node"
      (let [td {:type :element :tag :td :attrs {} :content ["hello world"]}]
        (is (= "hello world" (f td)))))
    (testing "collapses internal whitespace"
      (let [td {:type :element :tag :td :attrs {} :content ["  hello   world  "]}]
        (is (= "hello world" (f td)))))
    (testing "handles nested elements"
      (let [td {:type :element :tag :td :attrs {}
                :content [{:type :element :tag :span :attrs {} :content ["nested"]}]}]
        (is (= "nested" (f td)))))
    (testing "non-breaking space is normalised to regular space"
      (let [td {:type :element :tag :td :attrs {} :content [(str "1" \u00A0 "234")]}]
        (is (= "1 234" (f td)))))
    (testing "cell with only nbsp returns blank after normalisation"
      (let [td {:type :element :tag :td :attrs {} :content ["\u00A0"]}]
        (is (str/blank? (f td)))))))

(deftest row-cells-test
  (let [f row-cells
        tr {:type :element :tag :tr :attrs {}
            :content [{:type :element :tag :th :attrs {} :content ["Header"]}
                      {:type :element :tag :td :attrs {} :content ["Data"]}]}
        cells (f tr)]
    (testing "th and td cells both yield their plain text, one entry per cell"
      (is (= ["Header" "Data"] cells)))))

(deftest row-cells-direct-children-only-test
  (let [f row-cells
        ;; Nested table inside a td — inner cells should NOT appear in outer row
        tr {:type :element :tag :tr :attrs {}
            :content [{:type :element :tag :td :attrs {} :content ["outer"]}
                      {:type :element :tag :td :attrs {}
                       :content [{:type :element :tag :table :attrs {}
                                  :content [{:type :element :tag :tr :attrs {}
                                             :content [{:type :element :tag :td :attrs {}
                                                        :content ["inner"]}]}]}]}]}
        cells (f tr)]
    (testing "only direct td/th children are counted"
      (is (= 2 (count cells))))))

(deftest row-cells-dom-order-test
  (let [f row-cells]
    (testing "mixed th/td cells preserve DOM order, not th-first"
      ;; Row: td "A", th "B", td "C" — th-first bug would produce B, A, C
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {} :content ["A"]}
                          {:type :element :tag :th :attrs {} :content ["B"]}
                          {:type :element :tag :td :attrs {} :content ["C"]}]}
            cells (f tr)]
        (is (= ["A" "B" "C"] cells))))))

(deftest row-cells-colspan-test
  (let [f row-cells]
    (testing "colspan=3 occupies 3 grid positions; the text is in the first only"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :th :attrs {:colspan "3"} :content ["Period"]}
                          {:type :element :tag :td :attrs {} :content ["Value"]}]}
            cells (f tr)]
        (is (= ["Period" "" "" "Value"] cells))))
    (testing "colspan=1 (explicit) produces exactly 1 entry"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {:colspan "1"} :content ["X"]}]}
            cells (f tr)]
        (is (= 1 (count cells)))))
    (testing "missing colspan attr produces 1 entry (default)"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {} :content ["Y"]}]}
            cells (f tr)]
        (is (= 1 (count cells)))))
    (testing "invalid colspan falls back to 1"
      (let [tr {:type :element :tag :tr :attrs {}
                :content [{:type :element :tag :td :attrs {:colspan "bad"} :content ["Z"]}]}
            cells (f tr)]
        (is (= 1 (count cells)))))))

(defn- html-rows
  "The direct tr nodes of the first table in an HTML snippet."
  [html]
  (#'edgar.tables/direct-rows
   (first (sel/select (sel/tag :table) (hickory/as-hickory (hickory/parse html))))))

(deftest layout-rows-rowspan-test
  (let [rows (#'edgar.tables/layout-rows
              (html-rows "<table>
                <tr><td rowspan=\"2\">Label</td><td colspan=\"2\">2025</td></tr>
                <tr><td>Amount</td><td>Rate</td></tr>
                <tr><td>Notes</td><td>100</td><td>4%</td></tr>
              </table>"))]
    (testing "a rowspan cell covers its column in the next row, shifting that row's cells right"
      (is (= [["Label" "2025" ""] ["" "Amount" "Rate"] ["Notes" "100" "4%"]]
             (mapv :cells rows))))
    (testing ":spans are the grid ranges of each row's own cells"
      (is (= [[[0 1] [1 3]] [[1 2] [2 3]] [[0 1] [1 2] [2 3]]]
             (mapv :spans rows))))))

;;; ---------------------------------------------------------------------------
;;; merge-fragments and dash placeholders
;;; ---------------------------------------------------------------------------

(deftest merge-fragments-test
  (let [f #'edgar.tables/merge-fragments]
    (testing "a currency symbol joins the number to its right, at the number's position"
      (is (= ["Americas" "" "$178,353" ""] (f ["Americas" "$" "178,353" ""]))))
    (testing "% and ) join the number to their left"
      (is (= ["7%" "" ""] (f ["7" "" "%"])))
      (is (= ["(4)%" ""] (f ["(4" ")%"])))
      (is (= ["" "$(1,234)" ""] (f ["$" "(1,234" ")"]))))
    (testing "currency symbol before a dash placeholder"
      (is (= ["" "$—"] (f ["$" "—"]))))
    (testing "fragments next to text are left alone"
      (is (= ["$" "n/a"] (f ["$" "n/a"])))
      (is (= ["Total" "%"] (f ["Total" "%"]))))))

(deftest dash-placeholder-test
  (let [f #'edgar.tables/dash-placeholder?]
    (is (every? f ["—" "–" "-" "$—" "$ —" "—%"]))
    (is (not-any? f ["" "n/a" "-5" "2025 – 2062"]))))

;;; ---------------------------------------------------------------------------
;;; extract-table — private fn, using inline HTML
;;; ---------------------------------------------------------------------------

(deftest extract-table-test
  (let [f #'edgar.tables/extract-table
        table-html "<table>
          <tr><th>Company</th><th>Revenue</th><th>Profit</th></tr>
          <tr><td>AAPL</td><td>394328</td><td>99803</td></tr>
          <tr><td>MSFT</td><td>211915</td><td>72738</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse table-html))
        table-node (first (sel/select (sel/tag :table) tree))
        result (f table-node 0 {})]
    (testing "returns a dataset"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset result)))
    (testing "has correct column count"
      (is (= 3 (ds/column-count result))))
    (testing "has correct row count"
      (is (= 2 (ds/row-count result))))
    (testing "numeric columns are typed"
      (let [rev-col (ds/column result "Revenue")]
        (is (every? number? rev-col))))))

(deftest extract-table-layout-returns-nil-test
  (let [f #'edgar.tables/extract-table
        layout-html "<table>
          <tr><td>Layout text spanning full width</td></tr>
          <tr><td>Another single-cell row</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse layout-html))
        table-node (first (sel/select (sel/tag :table) tree))]
    (testing "layout table returns nil"
      (is (nil? (f table-node 0 {}))))))

(deftest extract-table-blank-header-cell-alignment-test
  ;; Regression test for Issue #6:
  ;; Header row ["A" "" "B"] was previously stripped to ["A" "B"] (2 cols),
  ;; misaligning 3-column data rows and silently dropping the middle column.
  (let [f #'edgar.tables/extract-table
        html "<table>
          <tr><th>Company</th><th></th><th>Revenue</th></tr>
          <tr><td>AAPL</td><td>2024</td><td>394328</td></tr>
          <tr><td>MSFT</td><td>2024</td><td>211915</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse html))
        table-node (first (sel/select (sel/tag :table) tree))
        result (f table-node 0 {})]
    (testing "returns a dataset"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset result)))
    (testing "3 columns preserved even though middle header cell is blank"
      (is (= 3 (ds/column-count result))))
    (testing "Revenue column is at index 2, not index 1"
      (let [col-names (mapv name (ds/column-names result))]
        (is (= "Revenue" (nth col-names 2)))))
    (testing "Revenue data is not shifted — contains 394328 and 211915"
      (let [rev-col (ds/column result "Revenue")]
        (is (= #{394328 211915} (set rev-col)))))
    (testing "middle column (auto-named col_1) contains the year values 2024"
      ;; blank header → auto-named "col_1"
      (let [col-names (set (map name (ds/column-names result)))]
        (is (contains? col-names "col_1"))))))

(deftest extract-table-nested-no-double-count-test
  (let [f #'edgar.tables/extract-table
        ;; Outer table has 2 data rows; each td in row 2 contains a nested table.
        ;; Without the direct-rows fix, sel/select would also collect the inner <tr>
        ;; nodes, inflating the row count.
        html "<table>
          <tr><th>Company</th><th>Revenue</th></tr>
          <tr><td>AAPL</td><td><table><tr><td>inner</td></tr></table>394328</td></tr>
          <tr><td>MSFT</td><td>211915</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse html))
        table-node (first (sel/select (sel/tag :table) tree))
        result (f table-node 0 {})]
    (testing "returns a dataset (not nil)"
      (is (some? result)))
    (testing "nested-table rows are not double-counted — exactly 2 data rows"
      (is (= 2 (ds/row-count result))))))

;;; ---------------------------------------------------------------------------
;;; Fixture HTML file — integration test for extract-tables via mock filing
;;; ---------------------------------------------------------------------------

(def ^:private fixture-tables-html
  (slurp (io/resource "fixtures/tables.html")))

(deftest extract-tables-fixture-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] fixture-tables-html)]
                 (tables/extract-tables {:form "10-K"}))]
    (testing "returns a seq"
      (is (seqable? result)))
    (testing "finds the 3 data tables (layout table excluded)"
      (is (= ["table-0" "table-2" "table-3"] (map ds/dataset-name result))))
    (testing "all results are datasets"
      (is (every? #(instance? tech.v3.dataset.impl.dataset.Dataset %) result)))
    (testing "first table has Company/Revenue/Net Income columns, in order"
      (is (= ["Company" "Revenue" "Net Income"] (ds/column-names (first result)))))
    (testing "numeric values are inferred as numbers"
      (let [first-ds (first result)]
        (is (= [:string :int64 :int64]
               (mapv #(-> (ds/column first-ds %) meta :datatype) (ds/column-names first-ds))))
        (is (= [394328 211915 282836] (vec (ds/column first-ds "Revenue"))))))
    (testing "layout-only table (single-cell rows) is excluded"
      (let [all-col-counts (map ds/column-count result)]
        (is (every? #(>= % 2) all-col-counts))))))

(deftest extract-tables-dedup-columns-fixture-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] fixture-tables-html)]
                 (tables/extract-tables {:form "10-K"}))
        ;; The last table in the fixture has duplicate "Name" headers
        last-ds (last result)]
    (testing "duplicate column names are suffixed in fixture table"
      (is (= ["Name" "Name_1" "Value"] (ds/column-names last-ds))))))

(deftest extract-tables-nth-option-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] fixture-tables-html)]
                 (tables/extract-tables {:form "10-K"} :n 0))]
    (testing ":n 0 returns a single dataset (not a seq)"
      (is (instance? tech.v3.dataset.impl.dataset.Dataset result)))))

(deftest extract-tables-nth-out-of-range-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] fixture-tables-html)]
                 (tables/extract-tables {:form "10-K"} :n 9999))]
    (testing ":n out of range returns nil"
      (is (nil? result)))))

(deftest extract-tables-min-rows-filter-test
  (let [extract (fn [html & opts]
                  (with-redefs [edgar.filing/filing-html (fn [_] html)]
                    (apply tables/extract-tables {:form "10-K"} opts)))]
    (testing "fixture data tables have 3, 3 and 2 data rows"
      (is (= 3 (count (extract fixture-tables-html :min-rows 1))))
      (is (= ["table-0" "table-2"]
             (map ds/dataset-name (extract fixture-tables-html :min-rows 3))))
      (is (= 0 (count (extract fixture-tables-html :min-rows 5)))))
    (testing ":min-rows 1 keeps a table with a single data row; the default does not"
      (let [html "<html><body><table>
                    <tr><th>Metric</th><th>2025</th></tr>
                    <tr><td>Revenue</td><td>100</td></tr>
                  </table></body></html>"]
        (is (= 0 (count (extract html))))
        (is (= [["Metric" "2025"] 1]
               (let [[d] (extract html :min-rows 1)]
                 [(ds/column-names d) (ds/row-count d)])))
        (is (= 1 (count (extract html :min-rows 0))))))))

(deftest extract-tables-nil-html-test
  (testing "nil html returns empty seq (not a crash)"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] nil)]
                   (tables/extract-tables {:form "10-K"}))]
      (is (= [] result))))
  (testing "nil html with :n returns nil (not a crash)"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] nil)]
                   (tables/extract-tables {:form "10-K"} :n 0))]
      (is (nil? result))))
  (testing "blank html returns empty seq"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] "   ")]
                   (tables/extract-tables {:form "10-K"}))]
      (is (= [] result))))
  (testing "plain text (no HTML tags) returns empty seq"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] "ITEM 1. BUSINESS\nSome plain text.")]
                   (tables/extract-tables {:form "10-K"}))]
      (is (= [] result))))
  (testing "plain text with :n returns nil"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] "ITEM 1. BUSINESS\nSome plain text.")]
                   (tables/extract-tables {:form "10-K"} :n 0))]
      (is (nil? result))))
  (testing "valid HTML with tables still works after guard"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] fixture-tables-html)]
                   (tables/extract-tables {:form "10-K"}))]
      (is (seq result))
      (is (every? #(instance? tech.v3.dataset.impl.dataset.Dataset %) result)))))

;;; ---------------------------------------------------------------------------
;;; Real Workiva/iXBRL tables — trimmed from Apple's fiscal 2025 10-K
;;; ---------------------------------------------------------------------------

(def ^:private aapl-tables-html
  (slurp (io/resource "fixtures/aapl_10k_tables.html")))

(defn- aapl-tables []
  (with-redefs [edgar.filing/filing-html (fn [_] aapl-tables-html)]
    (vec (tables/extract-tables {:form "10-K"}))))

(defn- col-types [d]
  (mapv #(-> (ds/column d %) meta :datatype) (ds/column-names d)))

(deftest aapl-net-sales-by-segment-test
  ;; Grid: empty first row; label colspan 3; "$" and the number in two
  ;; cells under a colspan-3 header; "%" in its own cell after "7"/"(4)".
  (let [d (first (aapl-tables))]
    (testing "one column per header cell, no duplicated or all-blank columns"
      (is (= ["col_0" "2025" "Change" "2024" "Change_1" "2023"] (ds/column-names d)))
      (is (= [:string :int64 :int64 :int64 :int64 :int64] (col-types d))))
    (testing "row labels appear once"
      (is (= ["Americas" "Europe" "Greater China" "Japan" "Rest of Asia Pacific"
              "Total net sales"]
             (vec (ds/column d "col_0")))))
    (testing "\"$\" fragments merge into the number in the same column"
      (is (= [178353 111032 64377 28703 33696 416161] (vec (ds/column d "2025"))))
      (is (= [162560 94294 72559 24257 29615 383285] (vec (ds/column d "2023")))))
    (testing "\"%\" fragments merge; parentheses mean negative"
      (is (= [7 10 -4 15 10 6] (vec (ds/column d "Change"))))
      (is (= [3 7 -8 3 4 2] (vec (ds/column d "Change_1")))))))

(deftest aapl-term-debt-test
  ;; rowspan=2 header cells over a sub-header row ("Amount" / "Effective
  ;; Interest Rate" under each year) and "—" placeholders.
  (let [d (second (aapl-tables))]
    (testing "rowspan keeps the sub-header aligned; it is folded into the names"
      (is (= ["col_0" "Maturities (calendar year)"
              "2025 Amount (in millions)" "2025 Effective Interest Rate"
              "2024 Amount (in millions)" "2024 Effective Interest Rate"]
             (ds/column-names d))))
    (testing "amount columns are numeric despite \"—\" and \"(309)\""
      (is (= :int64 (-> (ds/column d "2025 Amount (in millions)") meta :datatype)))
      (is (= [nil 86781 nil 4500 91281 -309 -294 90678 -12350 78328]
             (vec (ds/column d "2025 Amount (in millions)"))))
      (is (= [nil 97341 nil nil 97341 -321 -358 96662 -10912 85750]
             (vec (ds/column d "2024 Amount (in millions)")))))
    (testing "text columns keep their text"
      (is (= "Fixed-rate 0.000% – 4.850% notes" (nth (ds/column d "col_0") 1)))
      (is (= "0.03% – 5.75%" (nth (ds/column d "2025 Effective Interest Rate") 1))))
    (testing "an unresolvable unitRef (no xbrli:unit defs in the fixture) is kept as-is"
      (is (= {:unit "usd" :scale 6}
             (-> (ds/column d "2025 Amount (in millions)")
                 meta (select-keys [:unit :scale])))))))

(deftest label-less-sub-header-rows-fold-test
  ;; A lone "(unaudited)" or date row under one header cell leaked into the
  ;; data (GOOGL balance sheet), keeping the column string-typed.
  (let [f #'edgar.tables/extract-table
        html "<table>
          <tr><th>Metric</th><th>As of December 31, 2025</th><th>As of September 30, 2026</th></tr>
          <tr><td></td><td></td><td>(unaudited)</td></tr>
          <tr><td>Cash</td><td>23,264</td><td>24,459</td></tr>
          <tr><td>Receivables</td><td>56,334</td><td>57,166</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse html))
        d (f (first (sel/select (sel/tag :table) tree)) 0 {})]
    (testing "the (unaudited) row folds into the column name"
      (is (= ["Metric" "As of December 31, 2025" "As of September 30, 2026 (unaudited)"]
             (ds/column-names d))))
    (testing "both value columns are numeric"
      (is (= [:string :int64 :int64] (col-types d)))
      (is (= [24459 57166] (vec (ds/column d "As of September 30, 2026 (unaudited)")))))
    (testing "a numeric or labeled first data row does not fold"
      (let [plain (f (first (sel/select (sel/tag :table)
                                        (hickory/as-hickory (hickory/parse "<table>
                        <tr><th>Exhibit</th><th>Description</th></tr>
                        <tr><td>EX-31.1</td><td>Certification</td></tr>
                        <tr><td>EX-32.1</td><td>Certification</td></tr>
                      </table>"))))
                     0 {})]
        (is (= 2 (ds/row-count plain)))
        (is (= ["Exhibit" "Description"] (ds/column-names plain)))))))

(deftest labeled-all-text-splitting-row-stays-data-test
  ;; An all-text first data row with a real label (a director or signature
  ;; grid under a colspan'd header) is data, even though it is the row that
  ;; splits the header range — it must not fold into the column names.
  (let [f #'edgar.tables/extract-table
        html "<table>
          <tr><th>Category</th><th colspan=\"2\">Name</th></tr>
          <tr><td>Director</td><td>John</td><td>Smith</td></tr>
          <tr><td>Officer</td><td>Jane</td><td>Doe</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse html))
        d (f (first (sel/select (sel/tag :table) tree)) 0 {})]
    (is (= ["Category" "Name" "Name_1"] (ds/column-names d)))
    (is (= 2 (ds/row-count d)))
    (is (= ["Director" "Officer"] (vec (ds/column d "Category"))))))

(deftest rowspan-hole-in-header-keeps-column-test
  ;; A rowspan from a dropped sparse row (fewer than two non-blank cells)
  ;; can occupy part of the header row; grid positions its spans leave
  ;; uncovered must still become columns instead of silently dropping data.
  (let [f #'edgar.tables/extract-table
        html "<table>
          <tr><td rowspan=\"2\">Title</td><td colspan=\"2\"></td></tr>
          <tr><td>Revenue</td><td>Profit</td></tr>
          <tr><td>Alpha</td><td>1</td><td>2</td></tr>
          <tr><td>Beta</td><td>3</td><td>4</td></tr>
        </table>"
        tree (hickory/as-hickory (hickory/parse html))
        d (f (first (sel/select (sel/tag :table) tree)) 0 {})]
    (is (= ["col_0" "Revenue" "Profit"] (ds/column-names d)))
    (is (= [["Alpha" 1 2] ["Beta" 3 4]]
           (mapv (juxt #(get % "col_0") #(get % "Revenue") #(get % "Profit"))
                 (ds/rows d))))))

;;; ---------------------------------------------------------------------------
;;; Real paired amount + "% of revenues" columns — trimmed from Alphabet's
;;; Q3 2026 10-Q. Each period header spans two years; two sub-header rows
;;; ("September 30," and the years) sit above the data, and in the first
;;; table each year holds an amount + % pair that must not be merged into
;;; one fabricated number ("67,681 53" → 6768153).
;;; ---------------------------------------------------------------------------

(def ^:private googl-tables-html
  (slurp (io/resource "fixtures/googl_10q_tables.html")))

(defn- googl-tables []
  (with-redefs [edgar.filing/filing-html (fn [_] googl-tables-html)]
    (vec (tables/extract-tables {:form "10-Q"}))))

(deftest googl-revenues-by-geography-test
  (let [d (first (googl-tables))]
    (testing "each year splits into its own amount and % columns, no pair merged"
      (is (= ["col_0"
              "Three Months Ended September 30, 2025"
              "Three Months Ended September 30, 2025_1"
              "Three Months Ended September 30, 2026"
              "Three Months Ended September 30, 2026_1"
              "Nine Months Ended September 30, 2025"
              "Nine Months Ended September 30, 2025_1"
              "Nine Months Ended September 30, 2026"
              "Nine Months Ended September 30, 2026_1"]
             (ds/column-names d))))
    (testing "the two sub-header rows are folded, not left as data"
      (is (= ["United States" "EMEA(1)" "APAC(1)" "Other Americas(1)"
              "Hedging gains (losses)" "Total revenues"]
             (vec (ds/column d "col_0")))))
    (testing "every value column is numeric and holds the filed figures"
      (is (= [:string :int64 :int64 :int64 :int64 :int64 :int64 :int64 :int64]
             (col-types d)))
      (is (= [48758 29911 17819 6065 -207 102346]
             (vec (ds/column d "Three Months Ended September 30, 2025"))))
      (is (= [48 29 17 6 0 100]
             (vec (ds/column d "Three Months Ended September 30, 2025_1"))))
      (is (= [67681 32695 19906 7101 194 127577]
             (vec (ds/column d "Three Months Ended September 30, 2026")))))
    (testing "iXBRL tagging becomes column metadata, unit refs resolved"
      (is (= {:unit "USD" :scale 6}
             (-> (ds/column d "Three Months Ended September 30, 2026")
                 meta (select-keys [:unit :scale])))
          "amounts are USD in millions")
      (is (= {:unit "pure" :scale -2}
             (-> (ds/column d "Three Months Ended September 30, 2026_1")
                 meta (select-keys [:unit :scale])))
          "the % of revenues columns are percentages")
      (is (= {} (-> (ds/column d "col_0") meta (select-keys [:unit :scale])))
          "the untagged label column carries no unit metadata"))))

(deftest googl-disaggregated-revenues-test
  ;; Regression: the "September 30," and year rows used to stay as data, so
  ;; the 2025 columns kept strings ("$56,567") while the 2026 columns were
  ;; coerced to numbers — mixed types across one line item.
  (let [d (second (googl-tables))]
    (testing "year sub-header splits each period and folds into the names"
      (is (= ["col_0"
              "Three Months Ended September 30, 2025"
              "Three Months Ended September 30, 2026"
              "Nine Months Ended September 30, 2025"
              "Nine Months Ended September 30, 2026"]
             (ds/column-names d))))
    (testing "all value columns are numeric — no mixed types across years"
      (is (= [:string :int64 :int64 :int64 :int64] (col-types d))))
    (testing "values parse with $, commas and parentheses handled"
      (is (= "Google Search & other" (first (ds/column d "col_0"))))
      (is (= 56567 (first (ds/column d "Three Months Ended September 30, 2025"))))
      (is (= 63350 (first (ds/column d "Three Months Ended September 30, 2026"))))
      (is (= [-207 194] [(nth (ds/column d "Three Months Ended September 30, 2025") 8)
                         (nth (ds/column d "Three Months Ended September 30, 2026") 8)]))
      (is (= 102346 (last (ds/column d "Three Months Ended September 30, 2025")))))))

(deftest euro-sign-reference-test
  (testing "a euro sign written as the Windows-1252 reference &#128; joins its number"
    (let [html (str "<html><body><table>"
                    "<tr><td>Costs</td><td colspan=\"2\">2008</td><td colspan=\"2\">2007</td></tr>"
                    "<tr><td>Fiber</td><td>&#128;</td><td>247</td><td>&#128;</td><td>192</td></tr>"
                    "<tr><td>Labor</td><td></td><td>36</td><td></td><td>46</td></tr>"
                    "</table></body></html>")
          d (with-redefs [edgar.filing/filing-html (fn [_] html)]
              (tables/extract-tables {} :n 0))]
      (is (= ["Costs" "2008" "2007"] (ds/column-names d)))
      (is (= [["Fiber" 247 192] ["Labor" 36 46]]
             (mapv (fn [[l & ns]] (into [l] (map long) ns)) (ds/rowvecs d)))))))

;;; ---------------------------------------------------------------------------
;;; Repeated headers, notes in the header, empty first columns, lists
;;; ---------------------------------------------------------------------------

(defn- tables-of [& rows]
  (with-redefs [edgar.filing/filing-html
                (fn [_] (str "<html><body><table>" (str/join rows) "</table></body></html>"))]
    (vec (tables/extract-tables {}))))

(defn- tr [& cells] (str "<tr>" (str/join (map #(str "<td>" % "</td>") cells)) "</tr>"))

(defn- rows-of [d] (mapv (fn [row] (mapv #(if (number? %) (long %) %) row)) (ds/rowvecs d)))

(deftest repeated-header-row-test
  (testing "a header that the table repeats for a second period is left out, so the columns stay numeric"
    (let [[d] (tables-of (tr "(In millions)" "Wrangler" "Lee" "Total")
                         (tr "Three months ended September 2026" "" "" "")
                         (tr "Revenues" "410" "190" "600")
                         (tr "Profit" "70" "20" "90")
                         (tr "(in millions)" "Wrangler" "Lee" "Total")
                         (tr "Three months ended September 2025" "" "" "")
                         (tr "Revenues" "400" "200" "600"))]
      (is (= ["(In millions)" "Wrangler" "Lee" "Total"] (ds/column-names d)))
      (is (= [["Three months ended September 2026" nil nil nil] ["Revenues" 410 190 600] ["Profit" 70 20 90]
              ["Three months ended September 2025" nil nil nil] ["Revenues" 400 200 600]]
             (rows-of d)))))
  (testing "with its sub-header row"
    (let [periods "<tr><td></td><td colspan=\"2\">Three months</td><td colspan=\"2\">Nine months</td></tr>"
          [d] (tables-of periods
                         (tr "" "2026" "2025" "2026" "2025")
                         (tr "Sales" "10" "9" "30" "27")
                         periods
                         (tr "" "2026" "2025" "2026" "2025")
                         (tr "Costs" "7" "6" "21" "18")
                         (tr "Income" "3" "3" "9" "9"))]
      (is (= ["col_0" "Three months 2026" "Three months 2025" "Nine months 2026" "Nine months 2025"] (ds/column-names d)))
      (is (= [["Sales" 10 9 30 27] ["Costs" 7 6 21 18] ["Income" 3 3 9 9]] (rows-of d)))))
  (testing "a data row with the words of the header in other columns stays"
    (let [[d] (tables-of (tr "Name" "Shares") (tr "Shares" "Name") (tr "Smith" "100"))]
      (is (= 2 (ds/row-count d))))))

(deftest zero-width-spaces-test
  (testing "cells that only hold a zero-width space are empty: the header is the row with the years"
    (let [z "&#8203;"
          [d] (tables-of (tr z z z) (tr z "2026" "2025") (tr "Sales" "10" "9") (tr "Costs" "7" "6"))]
      (is (= ["col_0" "2026" "2025"] (ds/column-names d)))
      (is (= [["Sales" 10 9] ["Costs" 7 6]] (rows-of d))))))

(deftest note-in-the-label-column-test
  (testing "the last line of a header with a note on the units in the label column is folded"
    (let [[d] (tables-of "<tr><td></td><td colspan=\"2\">Less Than 12 Months</td><td colspan=\"2\">Total</td></tr>"
                         (tr "(Dollars in thousands)" "Value" "Loss" "Value" "Loss")
                         (tr "Treasury securities" "4,964" "34" "4,964" "34")
                         (tr "Agency securities" "21,988" "1,725" "21,988" "1,725"))]
      (is (= ["(Dollars in thousands)" "Less Than 12 Months Value" "Less Than 12 Months Loss" "Total Value" "Total Loss"]
             (ds/column-names d)))
      (is (= [["Treasury securities" 4964 34 4964 34] ["Agency securities" 21988 1725 21988 1725]] (rows-of d)))))
  (testing "also above the years, which are numbers"
    (let [[d] (tables-of "<tr><td></td><td colspan=\"2\">Three months</td><td colspan=\"2\">Nine months</td></tr>"
                         (tr "In millions, except per share amounts" "2026" "2025" "2026" "2025")
                         (tr "Sales" "10" "9" "30" "27")
                         (tr "Costs" "7" "6" "21" "18"))]
      (is (= ["In millions, except per share amounts" "Three months 2026" "Three months 2025" "Nine months 2026" "Nine months 2025"]
             (ds/column-names d)))
      (is (= [["Sales" 10 9 30 27] ["Costs" 7 6 21 18]] (rows-of d)))))
  (testing "a label in brackets that is no note stays data"
    (let [[d] (tables-of (tr "" "Plan" "Status") (tr "(a)" "Pension" "Frozen") (tr "(b)" "Savings" "Open"))]
      (is (= [["(a)" "Pension" "Frozen"] ["(b)" "Savings" "Open"]] (rows-of d))))))

(deftest empty-first-column-test
  (testing "the labels may stand in the second column: rows of text are data, not header lines"
    (let [[d] (tables-of (tr "" "Exhibit Number" "Description")
                         (tr "" "Exhibit 10.1" "Incentive plan")
                         (tr "" "Exhibit 10.2" "Form of award agreement"))]
      (is (= ["Exhibit Number" "Description"] (ds/column-names d)))
      (is (= [["Exhibit 10.1" "Incentive plan"] ["Exhibit 10.2" "Form of award agreement"]] (rows-of d))))))

(deftest list-set-as-a-table-test
  (testing "bullets or note marks with their texts are no data table"
    (is (= [] (tables-of (tr "•" "We may not raise capital.") (tr "•" "Our products are regulated.") (tr "•" "Others compete."))))
    (is (= [] (tables-of (tr "(1)" "Member of the committee.") (tr "(2)" "Includes 100 shares.") (tr "*" "Filed herewith."))))
    (is (= [] (tables-of (tr "" "●" "First.") (tr "" "●" "Second.") (tr "" "●" "Third.")))))
  (testing "a numbered table with figures stays"
    (is (= 1 (count (tables-of (tr "No." "Name" "Shares") (tr "1." "Smith" "100") (tr "2." "Jones" "200")))))))

(deftest header-line-above-test
  (testing "a single cell over the years, above the header, goes into the column names"
    (let [[d] (tables-of "<tr><td></td><td colspan=\"2\">Year Ended December 31,</td></tr>"
                         (tr "" "2025" "2024")
                         (tr "Sales" "10" "9")
                         (tr "Costs" "7" "6"))]
      (is (= ["col_0" "Year Ended December 31, 2025" "Year Ended December 31, 2024"] (ds/column-names d)))
      (is (= [["Sales" 10 9] ["Costs" 7 6]] (rows-of d)))))
  (testing "only over the columns it spans"
    (let [[d] (tables-of "<tr><td></td><td colspan=\"2\">Fair Value</td><td></td></tr>"
                         (tr "" "Level 1" "Level 2" "Cost")
                         (tr "Bonds" "10" "9" "18")
                         (tr "Funds" "7" "6" "12"))]
      (is (= ["col_0" "Fair Value Level 1" "Fair Value Level 2" "Cost"] (ds/column-names d)))))
  (testing "a title over the whole table, label column included, is none"
    (let [[d] (tables-of "<tr><td colspan=\"3\">Results of Operations</td></tr>"
                         (tr "" "2025" "2024")
                         (tr "Sales" "10" "9")
                         (tr "Costs" "7" "6"))]
      (is (= ["col_0" "2025" "2024"] (ds/column-names d))))))

(deftest note-marks-and-dashes-test
  (testing "note marks in the first column are no negative numbers"
    (let [[d] (tables-of (tr "" "Plan" "Shares") (tr "(1)" "Pension" "100") (tr "(2)" "Savings" "200"))]
      (is (= [["(1)" "Pension" 100] ["(2)" "Savings" 200]] (rows-of d)))))
  (testing "in a later column they are amounts"
    (let [[d] (tables-of (tr "" "2025" "2024") (tr "Loss" "(1)" "(2)") (tr "Other" "(3)" "(4)"))]
      (is (= [["Loss" -1 -2] ["Other" -3 -4]] (rows-of d)))))
  (testing "a column with nothing but dashes has no values, in a table of numbers"
    (let [[d] (tables-of (tr "" "2025" "2024") (tr "Sales" "10" "—") (tr "Costs" "7" "—"))]
      (is (= [["Sales" 10 nil] ["Costs" 7 nil]] (rows-of d)))))
  (testing "in a table of text the dashes stay"
    (let [[d] (tables-of (tr "Name" "Role" "Since") (tr "Smith" "Director" "—") (tr "Jones" "Chair" "—"))]
      (is (= [["Smith" "Director" "—"] ["Jones" "Chair" "—"]] (rows-of d))))))

(deftest cover-page-and-signatures-test
  (testing "the check boxes of the cover page are no data table"
    (is (= [] (tables-of (tr "Large accelerated filer" "☒" "Accelerated filer" "☐")
                         (tr "Non-accelerated filer" "☐" "Smaller reporting company" "☐")))))
  (testing "nor is a block of signatures"
    (is (= [] (tables-of (tr "Signature" "Title" "Date")
                         (tr "/s/ Jane Smith" "Chief Executive Officer" "February 26, 2026")
                         (tr "/s/ John Jones" "Chief Financial Officer" "February 26, 2026"))))))

(deftest table-without-a-header-test
  (testing "a first row with an amount is data: the columns have no names"
    (let [[d] (tables-of (tr "Balance, beginning of period" "$1,507" "$5")
                         (tr "Additions" "120" "—")
                         (tr "Balance, end of period" "$1,627" "$5"))]
      (is (= ["col_0" "col_1" "col_2"] (ds/column-names d)))
      (is (= [["Balance, beginning of period" 1507 5] ["Additions" 120 nil]
              ["Balance, end of period" 1627 5]]
             (rows-of d)))))
  (testing "years down the first column, as in a table of maturities"
    (let [[d] (tables-of (tr "2026" "$11,337") (tr "2027" "9,991") (tr "Thereafter" "50,000"))]
      (is (= [["2026" 11337] ["2027" 9991] ["Thereafter" 50000]] (rows-of d)))))
  (testing "a percentage, a decimal and a dash with a currency sign are amounts too"
    (doseq [cell ["21.0%" "(3.5)" "10.17" "$—"]]
      (is (= 2 (ds/row-count (first (tables-of (tr "First" cell) (tr "Second" "7"))))) cell)))
  (testing "a title above it stays out"
    (let [[d] (tables-of "<tr><td colspan=\"2\">Maturities of debt</td></tr>"
                         (tr "2026" "$11,337") (tr "2027" "9,991"))]
      (is (= [[2026 11337] [2027 9991]] (rows-of d)))))
  (testing "years, quarters and the marks of notes are what headers have"
    (doseq [header [["" "2025" "2024"] ["" "1" "2"] ["" "Sales (1)" "(2)"] ["" "Cases 1,2" "1,2"]]]
      (let [[d] (tables-of (apply tr header) (tr "Sales" "10" "9") (tr "Costs" "7" "6"))]
        (is (= [["Sales" 10 9] ["Costs" 7 6]] (rows-of d)) header))))
  (testing "a single row is no table"
    (is (= [] (tables-of (tr "JPMorgan Chase & Co./2025 Form 10-K" "259"))))))

(deftest check-boxes-in-a-symbol-font-test
  (testing "the kinds of filer tell the cover page when the boxes are letters"
    (is (= [] (tables-of (tr "Large accelerated filer" "x" "Accelerated filer" "o")
                         (tr "Non-accelerated filer" "o" "Smaller reporting company" "o"))))
    (is (= [] (tables-of (tr "Large accelerated filer" "¨" "Accelerated filer" "¨")
                         (tr "Emerging growth company" "¨" "" "")))))
  (testing "a table that only mentions them in a sentence stays"
    (is (= 1 (count (tables-of (tr "Status" "Since")
                               (tr "We are a large accelerated filer under the rules" "2019")
                               (tr "We were a smaller reporting company before" "2012")))))))
