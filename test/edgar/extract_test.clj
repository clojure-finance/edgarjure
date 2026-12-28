(ns edgar.extract-test
  (:require [clojure.test :refer [deftest is testing]]
            [edgar.extract :as extract]
            [edgar.filing]
            [edgar.text :as text]
            [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hickory.core :as hickory]))

;;; ---------------------------------------------------------------------------
;;; Item map completeness
;;; ---------------------------------------------------------------------------

(deftest items-10k-test
  (testing "contains standard 10-K items"
    (is (contains? extract/items-10k "1"))
    (is (contains? extract/items-10k "1A"))
    (is (contains? extract/items-10k "7"))
    (is (contains? extract/items-10k "7A"))
    (is (contains? extract/items-10k "8")))
  (testing "contains the newer items 1C, 9C and 16"
    (is (= "Cybersecurity" (get extract/items-10k "1C")))
    (is (contains? extract/items-10k "9C"))
    (is (= "Form 10-K Summary" (get extract/items-10k "16"))))
  (testing "all values are non-blank strings"
    (is (every? #(and (string? %) (seq %)) (vals extract/items-10k)))))

(deftest items-10q-test
  (testing "contains standard 10-Q items"
    (is (contains? extract/items-10q "I-1"))
    (is (contains? extract/items-10q "I-2"))
    (is (contains? extract/items-10q "II-1")))
  (testing "all values are non-blank strings"
    (is (every? #(and (string? %) (seq %)) (vals extract/items-10q)))))

(deftest items-8k-test
  (testing "contains every current 8-K item"
    (is (= #{"1.01" "1.02" "1.03" "1.04" "1.05"
             "2.01" "2.02" "2.03" "2.04" "2.05" "2.06"
             "3.01" "3.02" "3.03"
             "4.01" "4.02"
             "5.01" "5.02" "5.03" "5.04" "5.05" "5.06" "5.07" "5.08"
             "6.01" "6.02" "6.03" "6.04" "6.05" "6.06" "6.10"
             "7.01" "8.01" "9.01"}
           (set (keys extract/items-8k)))))
  (testing "all values are non-blank strings"
    (is (every? #(and (string? %) (seq %)) (vals extract/items-8k)))))

;;; ---------------------------------------------------------------------------
;;; items-for-form dispatch
;;; ---------------------------------------------------------------------------

(deftest items-for-form-test
  (testing "10-K returns items-10k"
    (is (= extract/items-10k (extract/items-for-form "10-K"))))
  (testing "10-Q returns items-10q"
    (is (= extract/items-10q (extract/items-for-form "10-Q"))))
  (testing "8-K returns items-8k"
    (is (= extract/items-8k (extract/items-for-form "8-K"))))
  (testing "amended forms return same map as their base form"
    (is (= extract/items-10k (extract/items-for-form "10-K/A")))
    (is (= extract/items-10q (extract/items-for-form "10-Q/A")))
    (is (= extract/items-8k (extract/items-for-form "8-K/A"))))
  (testing "pre-2009 and transition-report variants use their base form's items"
    (doseq [form ["10-K405" "10-K405/A" "10-KT" "10-KT/A" "10-KT405"]]
      (is (= extract/items-10k (extract/items-for-form form)) form))
    (doseq [form ["10-QSB" "10-QSB/A" "10-QT" "10-QT/A"]]
      (is (= extract/items-10q (extract/items-for-form form)) form))
    (doseq [form ["10-KSB" "10-KSB/A" "10-KSB40" "10-KSB40/A"]]
      (is (= extract/items-10ksb (extract/items-for-form form)) form)))
  (testing "10-KSB numbering: MD&A is item 6, controls and procedures 8A"
    (is (str/starts-with? (get extract/items-10ksb "6") "Management's Discussion"))
    (is (= "Controls and Procedures" (get extract/items-10ksb "8A"))))
  (testing "unknown form returns empty map"
    (is (= {} (extract/items-for-form "SC 13G")))
    (is (= {} (extract/items-for-form "4"))))
  (testing "nil form returns empty map"
    (is (= {} (extract/items-for-form nil)))))

;;; ---------------------------------------------------------------------------
;;; item-pattern regex
;;; ---------------------------------------------------------------------------

(deftest item-pattern-test
  (testing "matches standard 10-K item headings"
    (is (re-find extract/item-pattern "Item 1. Business"))
    (is (re-find extract/item-pattern "ITEM 1A. Risk Factors"))
    (is (re-find extract/item-pattern "Item 7  Management's Discussion"))
    (is (re-find extract/item-pattern "item 2.02 Results of Operations")))
  (testing "matches 10-Q Roman-numeral-prefixed item headings"
    (is (re-find extract/item-pattern "Item I-1. Financial Statements"))
    (is (re-find extract/item-pattern "ITEM II-1A. Risk Factors"))
    (is (re-find extract/item-pattern "Item I-2. Management's Discussion"))
    (is (re-find extract/item-pattern "Item II-6. Exhibits")))
  (testing "10-Q pattern captures correct item-id group"
    (is (= "I-1" (-> (re-find extract/item-pattern "Item I-1. Financial Statements") second
                     str/trim
                     (str/replace #"\s*[-\s]\s*(?=\d)" "-")
                     str/upper-case)))
    (is (= "II-1A" (-> (re-find extract/item-pattern "Item II-1A. Risk Factors") second
                       str/trim
                       (str/replace #"\s*[-\s]\s*(?=\d)" "-")
                       str/upper-case))))
  (testing "does not match non-item text"
    (is (nil? (re-find extract/item-pattern "The following table shows")))
    (is (nil? (re-find extract/item-pattern "Total revenues 1,234")))))

(deftest item-pattern-letter-suffix-test
  (let [id+title (fn [s] (when-let [m (re-find extract/item-pattern s)]
                           [(str/upper-case (nth m 1)) (str/trim (nth m 2))]))]
    (testing "1C and 9C are their own items, not item 1/9 with a \"C.\" title"
      (is (= ["1C" "Cybersecurity"] (id+title "Item 1C. Cybersecurity")))
      (is (= ["9C" "Disclosure Regarding Foreign Jurisdictions that Prevent Inspections"]
             (id+title "Item 9C.    Disclosure Regarding Foreign Jurisdictions that Prevent Inspections")))
      (is (= ["16" "Form 10-K Summary"] (id+title "Item 16. Form 10-K Summary"))))
    (testing "8-K dotted ids"
      (is (= ["5.07" "Submission of Matters to a Vote of Security Holders"]
             (id+title "Item 5.07 Submission of Matters to a Vote of Security Holders"))))
    (testing "a title glued to the id is not read as a letter suffix"
      (is (= ["1" "Business"] (id+title "Item 1Business")))
      (is (= ["1A" "Risk Factors"] (id+title "Item 1ARisk Factors"))))))

(deftest resolve-letter-suffix-test
  (let [f #'edgar.extract/resolve-letter-suffix]
    (testing "an all-caps title glued to the number gets its first letter back"
      (is (= ["1" "BUSINESS"] (f "1B" "USINESS" true nil)))
      (is (= ["2" "PROPERTIES"] (f "2P" "ROPERTIES" true nil)))
      (is (= ["7" "MANAGEMENT'S DISCUSSION"] (f "7M" "ANAGEMENT'S DISCUSSION" true nil)))
      (is (= ["9" "CHANGES IN AND DISAGREEMENTS"] (f "9C" "HANGES IN AND DISAGREEMENTS" true nil))))
    (testing "lettered items whose title does not spell the bare item's title keep the letter"
      (is (= ["1A" "RISK FACTORS"] (f "1A" "RISK FACTORS" true nil)))
      (is (= ["1B" "UNRESOLVED STAFF COMMENTS"] (f "1B" "UNRESOLVED STAFF COMMENTS" true nil)))
      (is (= ["7A" "QUANTITATIVE"] (f "7A" "QUANTITATIVE" true nil)))
      (is (= ["8A" "CONTROLS"] (f "8A" "CONTROLS" true extract/items-10ksb)))
      (is (= ["II-1A" "RISK FACTORS"] (f "II-1A" "RISK FACTORS" true extract/items-10q))))
    (testing "mixed-case adjacency keeps the letter (item-pattern already left 1Business alone)"
      (is (= ["1A" "Risk Factors"] (f "1A" "Risk Factors" true nil))))
    (testing "a separated title is never re-read"
      (is (= ["1B" "Business"] (f "1B" "Business" false nil))))
    (testing "ids without a letter are unchanged"
      (is (= ["5.07" "X"] (f "5.07" "X" true nil)))
      (is (= ["7" "MD&A"] (f "7" "MD&A" true nil))))))

(deftest extract-items-glued-all-caps-headings-test
  (let [html "<html><body>
               <p>ITEM 1BUSINESS</p><p>Business body.</p>
               <p>ITEM 1ARISK FACTORS</p><p>Risk body.</p>
               <p>ITEM 1BUNRESOLVED STAFF COMMENTS</p><p>None.</p>
               <p>ITEM 2PROPERTIES</p><p>Property body.</p>
               <p>ITEM 7AQUANTITATIVE AND QUALITATIVE DISCLOSURES</p><p>Market risk body.</p>
              </body></html>"
        text "ITEM 1BUSINESS\nBusiness body.\n\nITEM 1ARISK FACTORS\nRisk body.\n\nITEM 2PROPERTIES\nProperty body.\n"]
    (testing "HTML path"
      (let [result (with-redefs [edgar.filing/filing-html (fn [_] html)]
                     (extract/extract-items {:form "10-K"}))]
        (is (= #{"1" "1A" "1B" "2" "7A"} (set (keys result))))
        (is (= "BUSINESS" (get-in result ["1" :title])))
        (is (= "Business body." (get-in result ["1" :text])))
        (is (= "PROPERTIES" (get-in result ["2" :title])))
        (is (= "RISK FACTORS" (get-in result ["1A" :title])))))
    (testing "plain-text path"
      (let [result (with-redefs [edgar.filing/filing-html (fn [_] text)]
                     (extract/extract-items {:form "10-K405"}))]
        (is (= #{"1" "1A" "2"} (set (keys result))))
        (is (= "BUSINESS" (get-in result ["1" :title])))
        (is (= "Property body." (get-in result ["2" :text])))))))

;;; ---------------------------------------------------------------------------
;;; Inline HTML fixture — simple
;;; ---------------------------------------------------------------------------

(def ^:private simple-html
  "<html><body>
     <p>Table of Contents</p>
     <p>Item 1. Business</p>
     <p>Some business text here.</p>
     <p>Item 1A. Risk Factors</p>
     <p>Risk discussion here.</p>
     <p>Item 7. Management's Discussion and Analysis</p>
     <p>MD&amp;A text goes here.</p>
   </body></html>")

(deftest find-item-boundaries-test
  (let [f #'edgar.extract/find-item-boundaries
        flat-fn #'edgar.extract/flatten-nodes
        tree (-> simple-html hickory/parse hickory/as-hickory)
        flat (flat-fn tree)
        boundaries (f flat)]
    (testing "returns a non-empty seq for a document with item headings"
      (is (seq boundaries)))
    (testing "each boundary has :item-id :title :node-index"
      (is (every? #(and (contains? % :item-id)
                        (contains? % :title)
                        (contains? % :node-index))
                  boundaries)))
    (testing "boundaries are sorted by :node-index"
      (let [idxs (map :node-index boundaries)]
        (is (= idxs (sort idxs)))))
    (testing "finds item 1A"
      (is (some #(= "1A" (:item-id %)) boundaries)))
    (testing "finds item 7"
      (is (some #(= "7" (:item-id %)) boundaries))))

  (testing "u00A0 between Item and number is normalised — heading is found"
    (let [f #'edgar.extract/find-item-boundaries
          flat-fn #'edgar.extract/flatten-nodes
          nbsp-html (str "<html><body>"
                         "<p>Item\u00A07. Management\u2019s Discussion</p>"
                         "<p>Some MD&A content here.</p>"
                         "</body></html>")
          tree (-> nbsp-html hickory/parse hickory/as-hickory)
          flat (flat-fn tree)
          boundaries (f flat)]
      (is (some #(= "7" (:item-id %)) boundaries)
          "Item 7 heading with nbsp must be detected"))))

(deftest extract-items-1c-9c-do-not-overwrite-1-9-test
  ;; Regression: "Item 1C." used to parse as item "1" with title "C. ...",
  ;; and the last match per id won, so it replaced the real Item 1.
  (let [html "<html><body>
               <p>Item 1. Business</p><p>Business body.</p>
               <p>Item 1A. Risk Factors</p><p>Risk body.</p>
               <p>Item 1B. Unresolved Staff Comments</p><p>None.</p>
               <p>Item 1C. Cybersecurity</p><p>Cyber body.</p>
               <p>Item 9. Changes in and Disagreements with Accountants</p><p>None 9.</p>
               <p>Item 9C. Disclosure Regarding Foreign Jurisdictions that Prevent Inspections</p><p>Not applicable 9C.</p>
               <p>Item 16. Form 10-K Summary</p><p>Summary body.</p>
              </body></html>"
        result (with-redefs [edgar.filing/filing-html (fn [_] html)]
                 (extract/extract-items {:form "10-K"}))]
    (is (= #{"1" "1A" "1B" "1C" "9" "9C" "16"} (set (keys result))))
    (is (= "Business" (get-in result ["1" :title])))
    (is (= "Business body." (get-in result ["1" :text])))
    (is (= "Cybersecurity" (get-in result ["1C" :title])))
    (is (= "Cyber body." (get-in result ["1C" :text])))
    (is (= "Changes in and Disagreements with Accountants" (get-in result ["9" :title])))
    (is (= "None 9." (get-in result ["9" :text])))
    (is (= "Not applicable 9C." (get-in result ["9C" :text])))
    (is (= "Summary body." (get-in result ["16" :text])))))

(deftest find-item-boundaries-10q-test
  (let [f #'edgar.extract/find-item-boundaries
        flat-fn #'edgar.extract/flatten-nodes
        html "<html><body>
               <h2>Item I-1. Financial Statements</h2>
               <p>Balance sheet data here.</p>
               <h2>Item I-2. Management's Discussion and Analysis</h2>
               <p>Revenue increased this quarter.</p>
               <h2>ITEM II-1A. Risk Factors</h2>
               <p>Market risk disclosures.</p>
               <h2>Item II-6. Exhibits</h2>
               <p>Exhibit list.</p>
              </body></html>"
        tree (-> html hickory/parse hickory/as-hickory)
        flat (flat-fn tree)
        boundaries (f flat)
        ids (set (map :item-id boundaries))]
    (testing "finds all four 10-Q items with normalized ids"
      (is (= #{"I-1" "I-2" "II-1A" "II-6"} ids)))
    (testing "ids match items-10q keys exactly"
      (is (every? #(contains? @(resolve 'edgar.extract/items-10q) %) ids)))
    (testing "boundaries sorted by node-index"
      (is (= (map :node-index boundaries) (sort (map :node-index boundaries)))))
    (testing "titles extracted correctly"
      (let [bm (into {} (map (juxt :item-id :title) boundaries))]
        (is (str/includes? (get bm "I-1") "Financial"))
        (is (str/includes? (get bm "II-1A") "Risk"))))))

(deftest extract-items-html-test
  (let [f #'edgar.extract/extract-items-html
        tree (-> simple-html hickory/parse hickory/as-hickory)
        result (f tree #{"1A" "7"})]
    (testing "returns a map"
      (is (map? result)))
    (testing "keys are the requested item ids"
      (is (= #{"1A" "7"} (set (keys result)))))
    (testing "each value has :title :text :method"
      (is (every? #(and (contains? % :title)
                        (contains? % :text)
                        (contains? % :method))
                  (vals result))))
    (testing "method is :html-heading-boundaries"
      (is (every? #(= :html-heading-boundaries (:method %)) (vals result))))
    (testing "item 1A title contains Risk"
      (is (str/includes? (get-in result ["1A" :title]) "Risk")))
    (testing "item 7 text contains MD&A text"
      (is (str/includes? (get-in result ["7" :text]) "MD")))))

(deftest extract-items-html-boundary-slicing-test
  (testing "item text ends at next boundary even when intermediate items are not requested"
    (let [html "<html><body>
                  <h2>Item 1. Business</h2>
                  <p>Business description here.</p>
                  <h2>Item 1A. Risk Factors</h2>
                  <p>Risk content here.</p>
                  <h2>Item 7. Management Discussion</h2>
                  <p>MD&amp;A content here.</p>
                  <h2>Item 7A. Quantitative Disclosures</h2>
                  <p>Market risk content here.</p>
                  <h2>Item 8. Financial Statements</h2>
                  <p>Financial statements here.</p>
                </body></html>"
          f #'edgar.extract/extract-items-html
          tree (-> html hickory/parse hickory/as-hickory)
          result (f tree #{"1A" "7"})]
      (testing "returns only requested items"
        (is (= #{"1A" "7"} (set (keys result)))))
      (testing "item 1A text does not bleed into item 7 content"
        (let [text-1a (get-in result ["1A" :text])]
          (is (str/includes? text-1a "Risk content"))
          (is (not (str/includes? text-1a "MD&A content"))
              "1A text must stop at Item 7 boundary, not bleed into Item 7 or beyond")))
      (testing "item 7 text does not bleed into item 7A content"
        (let [text-7 (get-in result ["7" :text])]
          (is (str/includes? text-7 "MD"))
          (is (not (str/includes? text-7 "Market risk"))
              "Item 7 text must stop at Item 7A boundary")))))
  (testing "single requested item gets correct end boundary"
    (let [html "<html><body>
                  <h2>Item 1A. Risk Factors</h2>
                  <p>Risk content only.</p>
                  <h2>Item 2. Properties</h2>
                  <p>Properties content.</p>
                  <h2>Item 3. Legal Proceedings</h2>
                  <p>Legal content.</p>
                </body></html>"
          f #'edgar.extract/extract-items-html
          tree (-> html hickory/parse hickory/as-hickory)
          result (f tree #{"1A"})]
      (is (= #{"1A"} (set (keys result))))
      (let [text (get-in result ["1A" :text])]
        (is (str/includes? text "Risk content"))
        (is (not (str/includes? text "Properties"))
            "1A text must stop at Item 2 boundary even though Item 2 was not requested")))))

;;; ---------------------------------------------------------------------------
;;; Fixture HTML loaded from file — more complete 10-K
;;; ---------------------------------------------------------------------------

(def ^:private fixture-html
  (slurp (io/resource "fixtures/10k_simple.html")))

(deftest fixture-html-find-boundaries-test
  (let [tree (-> fixture-html hickory/parse hickory/as-hickory)
        flat (#'edgar.extract/flatten-nodes tree)
        boundaries (#'edgar.extract/find-item-boundaries flat)
        ids (set (map :item-id boundaries))]
    (testing "finds Item 1 from fixture"
      (is (contains? ids "1")))
    (testing "finds Item 1A from fixture"
      (is (contains? ids "1A")))
    (testing "finds Item 7 from fixture"
      (is (contains? ids "7")))
    (testing "finds Item 8 from fixture"
      (is (contains? ids "8")))
    (testing "item ids are upper-case strings"
      (is (every? string? ids)))))

(deftest fixture-html-extract-items-html-test
  (let [tree (-> fixture-html hickory/parse hickory/as-hickory)
        result (#'edgar.extract/extract-items-html tree #{"1A" "7"})]
    (testing "extracts item 1A from fixture"
      (is (contains? result "1A")))
    (testing "item 1A text contains risk content"
      (is (str/includes? (str/lower-case (get-in result ["1A" :text])) "risk")))
    (testing "extracts item 7 from fixture"
      (is (contains? result "7")))
    (testing "item 7 text contains financial/MD&A content"
      (let [text (str/lower-case (get-in result ["7" :text]))]
        (is (or (str/includes? text "revenue")
                (str/includes? text "operating")
                (str/includes? text "income")))))
    (testing "method is :html-heading-boundaries for all"
      (is (every? #(= :html-heading-boundaries (:method %)) (vals result))))))

;;; ---------------------------------------------------------------------------
;;; remove-tables
;;; ---------------------------------------------------------------------------

(def ^:private html-with-tables
  "<html><body>
     <p>Some text before.</p>
     <table><tr><td>Revenue</td><td>1000</td></tr></table>
     <p>Some text after.</p>
     <table><tr><td>Costs</td><td>800</td></tr></table>
   </body></html>")

(defn- items-of
  "extract-items on an HTML or plain-text body, as [title text] per item id."
  [body & {:keys [form] :or {form "10-K"} :as opts}]
  (update-vals (with-redefs [edgar.filing/filing-html (fn [_] body)]
                 (extract/extract-items {:form form} (dissoc opts :form)))
               (juxt :title :text)))

(def ^:private ids-of (comp set keys items-of))

(defn- html [& parts] (str "<html><body>" (str/join "\n" parts) "</body></html>"))

(deftest remove-tables-test
  (let [body (str/replace html-with-tables "<p>Some text before.</p>"
                          "<p>Item 1. Business</p><p>Some text before.</p>")]
    (testing "tables are part of the text by default"
      (is (= {"1" ["Business" "Some text before.\n\nRevenue 1000\n\nSome text after.\n\nCosts 800"]}
             (items-of body))))
    (testing "and left out with :remove-tables? true"
      (is (= {"1" ["Business" "Some text before.\n\nSome text after."]}
             (items-of body :remove-tables? true))))))

(deftest remove-tables-keeps-prose-test
  (let [sentence "The Company sold more of its products in the year, since prices were higher than before."
        row (fn [& cells] (str "<tr>" (str/join (map #(str "<td>" % "</td>") cells)) "</tr>"))
        table (fn [& rows] (str "<table>" (str/join rows) "</table>"))
        text (fn [& parts] (second ((items-of (apply html "<p>Item 7. Management's Discussion</p>" parts) :remove-tables? true) "7")))]
    (testing "the paragraphs of a page laid out as a table, and list entries"
      (is (= sentence (text (table (row sentence)))))
      (is (str/includes? (text (table (row "•" sentence))) sentence)))
    (testing "in a table with figures, only the sentences"
      (is (= sentence (text (table (row sentence) (row "Net sales" "1,000" "900"))))))
    (testing "a table within a page is judged on its own"
      (is (= (str sentence "\n\n" sentence)
             (text (table (row (str "<p>" sentence "</p>" (table (row "Net sales" "1,000")))) (row sentence))))))
    (testing "not a list of exhibits, nor a heading within figures"
      (is (= "Text." (text "<p>Text.</p>" (table (row "10.1" (str/join " " (repeat 4 sentence)))
                                                 (row "Adjustments to reconcile net income to cash provided by operating activities:"))))))))

(deftest quicklinks-test
  (testing "the list of links at the end of a document has no items (0001143996-03-000087)"
    (let [body (html "<p><a href=\"#q\">QuickLinks</a> -- Click here to rapidly navigate through this document</p>"
                     "<p>Item 1. Business</p><p>We lend.</p><p>Item 2. Properties</p><p>One office.</p>"
                     "<div><p>Item 15. Exhibits</p><p>None.</p>"
                     "<p>QuickLinks<a name=\"q\"></a></p><p><a>Item 1. Business</a></p><p><a>LOANS IN 2003</a></p>"
                     "<p><a>Item 2. Properties</a></p><p><a>Item 15. Exhibits</a></p></div>")]
      (is (= {"1" ["Business" "We lend."] "2" ["Properties" "One office."] "15" ["Exhibits" "None."]}
             (items-of body))))))

;; A heading set as a layout table, as in many filings of the 2000s.
(defn- heading-table [item title]
  (str "<TABLE STYLE=\"BORDER-COLLAPSE:COLLAPSE\" BORDER=\"0\" WIDTH=\"100%\">\n<TR>\n"
       "<TD WIDTH=\"10%\" VALIGN=\"top\" ALIGN=\"left\"><FONT SIZE=\"2\"><B><A NAME=\"toc_2\"></A>"
       item "</B></FONT></TD>\n"
       "<TD ALIGN=\"left\" VALIGN=\"top\"><FONT SIZE=\"2\"><U>" title "</U> </FONT></TD></TR></TABLE>"))

(def ^:private toc-table
  "<TABLE>
   <TR><TD>ITEM&nbsp;1.</TD><TD>BUSINESS</TD><TD>1</TD></TR>
   <TR><TD>ITEM&nbsp;1A.</TD><TD>RISK FACTORS</TD><TD>9</TD></TR>
   <TR><TD>ITEM&nbsp;2.</TD><TD>PROPERTIES</TD><TD>20</TD></TR>
   <TR><TD>ITEM&nbsp;3.</TD><TD>LEGAL PROCEEDINGS</TD><TD>21</TD></TR></TABLE>")

(deftest headings-set-as-tables-test
  ;; Regression: :remove-tables? true removed the headings as well, so items
  ;; were missing, or ran on to the end of the filing when only the headings
  ;; after them were tables.
  (let [data-table "<table><tr><td>Net sales</td><td>1,234</td></tr></table>"
        body (html toc-table
                   (heading-table "ITEM&nbsp;1." "BUSINESS")
                   "<p>We make widgets.</p>" data-table
                   (heading-table "ITEM&nbsp;1A." "RISK FACTORS")
                   "<p>Widgets may break.</p>"
                   "<p>Item 2. Properties</p><p>Two plants.</p>")]
    (testing "found, and what the table says is the heading, not the text"
      (is (= {"1" ["BUSINESS" "We make widgets."]
              "1A" ["RISK FACTORS" "Widgets may break."]
              "2" ["Properties" "Two plants."]}
             (items-of body :remove-tables? true))))
    (testing "the same items without :remove-tables?, plus the one only the contents name"
      (is (= {"1" ["BUSINESS" "We make widgets.\n\nNet sales 1,234"]
              "1A" ["RISK FACTORS" "Widgets may break."]
              "2" ["Properties" "Two plants."]}
             (dissoc (items-of body) "3")))))
  (testing "10-Q: PART headings set as tables still tell the parts apart"
    (is (= #{"I-1" "I-2" "II-1"}
           (set (keys (items-of (html (heading-table "PART I." "FINANCIAL INFORMATION")
                                      (heading-table "Item 1." "Financial Statements") "<p>a</p>"
                                      (heading-table "Item 2." "Management's Discussion") "<p>b</p>"
                                      (heading-table "PART II." "OTHER INFORMATION")
                                      (heading-table "Item 1." "Legal Proceedings") "<p>c</p>")
                                :form "10-Q" :remove-tables? true))))))
  (testing "a table that lays out the filing itself is kept, the tables in it are not"
    (let [long-text (str/join " " (repeat 100 "Widgets are made."))
          body (html "<table><tr><td>Item 1.</td><td>Business</td></tr>"
                     "<tr><td>" long-text "<table><tr><td>Net sales</td><td>1,234</td></tr></table></td></tr>"
                     "<tr><td>Item 1A.</td><td>Risk Factors</td></tr>"
                     "<tr><td>" long-text "</td></tr>"
                     "<tr><td>Item 2.</td><td>Properties</td></tr>"
                     "<tr><td>" long-text "</td></tr></table>")
          items (items-of body :remove-tables? true)]
      (is (= #{"1" "1A" "2"} (set (keys items))))
      (is (str/includes? (second (items "1")) "Widgets are made."))
      (is (not (str/includes? (second (items "1")) "Net sales"))))))

(deftest cross-reference-index-test
  (testing "an index at the end of the filing does not replace the real headings"
    (let [body (html "<p>Item 1. Business</p><p>We make widgets.</p>"
                     "<p>Item 1A. Risk Factors</p><p>Widgets may break.</p>"
                     "<p>Item 2. Properties</p><p>Two plants.</p>" toc-table)]
      (doseq [remove? [true false]]
        (is (= [["Business" "We make widgets."] ["Risk Factors" "Widgets may break."]]
               (map (items-of body :remove-tables? remove?) ["1" "1A"]))))))
  (testing "nor does a table of exhibits by item number of Regulation S-K"
    (let [body (html "<p>Item 3. Legal Proceedings</p><p>None.</p>"
                     "<p>Item 15. Exhibits</p><p>See below.</p>"
                     "<table><tr><td>Item 3.</td><td>Articles of Incorporation</td></tr>"
                     "<tr><td>3.1</td><td>Restated Certificate</td></tr></table>")]
      (doseq [remove? [true false]]
        (is (= ["Legal Proceedings" "None."] ((items-of body :remove-tables? remove?) "3")))))))

(deftest repeated-headings-test
  ;; Regression: the last heading of an item won, so page headers that repeat
  ;; the heading left only the last page of the section.
  (let [expected {"1" ["Business" "We make widgets."] "2" ["Properties" "Two plants."]}
        page (fn [header] (html toc-table
                                "<p>Item 1. Business</p><p>We make widgets.</p>"
                                header "<p>We sell them.</p>" header "<p>We repair them.</p>"
                                "<p>Item 2. Properties</p><p>Two plants.</p>"))]
    (doseq [header ["<p>Item 1. Business</p>" "<p>Item 1. Business (Continued)</p>"
                    "<p>ITEM 1. BUSINESS - CONT'D</p>" "<div><p><b>Item 1.</b> Business (cont.)</p></div>"
                    (heading-table "Item 1." "Business (continued)")]
            :let [items (items-of (page header) :remove-tables? true)]]
      (testing header
        (is (= (expected "2") (items "2")))
        (is (= "Business" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "We make widgets."))
        (is (str/ends-with? (second (items "1")) "We repair them.")))))
  (testing "a page header after the next heading does not reopen the section"
    (is (= ["Risk Factors" "Widgets may break."]
           ((items-of (html "<p>Item 1. Business</p><p>We make widgets.</p>"
                            "<p>Item 1A. Risk Factors</p><p>Widgets may break.</p>"
                            "<p>Item 2. Properties</p><p>Two plants.</p>"
                            "<p>Item 1A. Risk Factors (continued)</p><p>Stray.</p>"))
            "1A"))))
  (testing "a section whose only heading is marked as continued is kept"
    (is (= {"1" ["Business (continued)" "We make widgets."]}
           (items-of (html "<p>Item 1. Business (continued)</p><p>We make widgets.</p>")))))
  (testing "nested elements around one heading are one heading"
    (is (= {"1" ["Business" "We make widgets."]}
           (items-of (html "<div><div><p><b>Item 1. Business</b></p></div><p>We make widgets.</p></div>")))))
  (testing "a contents entry just before the real heading does not replace it"
    (is (= ["Business" "We make widgets."]
           ((items-of (html "<table><tr><td>Item 1.</td><td>Business</td><td>1</td></tr>"
                            "<tr><td>Ex-21.1</td><td>Subsidiaries</td></tr></table>"
                            "<p>Item 1. Business</p><p>We make widgets.</p>"))
            "1")))))

(deftest heading-of-another-item-test
  ;; Regression: "Item 1. Financial Statements" in the financial statements of
  ;; a 10-K replaced the Business section.
  (let [body (fn [& after] (apply html "<p>Item 1. Business</p><p>We make widgets.</p>"
                                  "<p>Item 8. Financial Statements and Supplementary Data</p><p>Index.</p>"
                                  after))
        foreign "<p>Item 1. Consolidated Financial Statements</p><p>Balance sheet.</p>"]
    (testing "within the item it names it is part of the text"
      (is (= {"1" ["Business" "We make widgets."]
              "8" ["Financial Statements and Supplementary Data"
                   "Index.\n\nItem 1. Consolidated Financial Statements\n\nBalance sheet."]}
             (items-of (body foreign)))))
    (testing "after another item it ends that item"
      (is (= {"1" ["Business" "We make widgets."]
              "8" ["Financial Statements and Supplementary Data" "Index."]
              "9B" ["Other Information" "None."]}
             (items-of (body "<p>Item 9B. Other Information</p><p>None.</p>" foreign)))))
    (testing "but it stands when the item has no other heading"
      (is (= {"14" ["Exhibits and Financial Statement Schedules" "List."]}
             (items-of (html "<p>Item 14. Exhibits and Financial Statement Schedules</p><p>List.</p>")))))))

(deftest thin-space-headings-test
  (testing "a thin or other special space after Item"
    (doseq [space ["&#8201;" "&#8194;" "&#8239;" "&nbsp;"]]
      (is (= {"5.02" ["Departure of Directors" "The director left."]
              "9.01" ["Financial Statements and Exhibits" "None."]}
             (items-of (html (str "<p>Item" space "5.02 Departure of Directors</p>") "<p>The director left.</p>"
                             (str "<p>Item" space "9.01" space "Financial Statements and Exhibits</p>") "<p>None.</p>")
                       :form "8-K"))))))

(deftest split-headings-test
  (testing "a heading over several elements has its whole title, and the text begins after it"
    (doseq [heading ["<div><span>Item 1A.</span><span>Risk Factors.</span></div>"
                     "<div><span>ITEM 1A. RIS</span><span>K FACTORS</span></div>"
                     "<p><font>Item 1A.</font></p><p><font>Risk Factors</font></p>"
                     "<p>Item 1A. Risk\nFactors</p>"
                     ;; an empty page header before the heading itself
                     "<div><p>PART I</p><p><span>Item 1A</span></p><p>&nbsp;</p></div><div><p><span>ITEM 1A. RIS</span><span>K FACTORS</span></p></div>"]]
      (let [[title text] ((items-of (html "<p>Item 1. Business</p><p>Widgets.</p>" heading
                                          "<p>The market may fall.</p><p>Item 2. Properties</p><p>None.</p>")) "1A")]
        (is (= "risk factors" (str/replace (str/lower-case title) "." "")))
        (is (= "The market may fall." text)))))
  (testing "a section that begins on the line of its heading"
    (is (= {"1B" ["Unresolved Staff Comments." "None"]
            "9A" ["Controls and Procedures." "See \"Controls\" at Page 106."]}
           (items-of (html "<div><span>Item 1B.</span> <span>Unresolved Staff Comments. None</span></div>"
                           "<div><span>Item 9A.</span> <span>Controls and Procedures. See \"Controls\" at Page 106.</span></div>")))))
  (testing "a page header, then a PART heading or a note before the heading itself: the text begins after the heading"
    (is (= {"1" ["BUSINESS" "Widgets."]
            "5" ["MARKET FOR COMMON EQUITY" "None."]}
           (items-of (html "<p>PART I</p><p>Item 1</p><p>Note</p><p>This report has estimates.</p><p>ITEM 1. BUSINESS</p><p>Widgets.</p>"
                           "<p>PART II</p><p>Item 5</p><p>PART II</p><p><span>ITEM 5. MARKET FOR</span> <span>COMMON EQUITY</span></p><p>None.</p>")))))
  (testing "text that is not a title stays text"
    (is (= {"10" ["" "In accordance with General Instruction G(3), this is omitted."]
            "3" ["Legal Proceedings" "We are a party to several proceedings."]}
           (items-of (html "<p><font>Item 10.</font></p><p>In accordance with General Instruction G(3), this is omitted.</p>"
                           "<p>Item 3. Legal Proceedings</p><p>We are a party to several proceedings.</p>")))))
  (testing "a title over several lines of a plain-text filing"
    (is (= {"7" ["MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS" "Sales grew."]
            "9" ["Changes in and Disagreements with Accountants on Accounting and Financial Disclosure." "None."]}
           (items-of (str "ITEM 7.\n     MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND\n     RESULTS OF OPERATIONS\n\nSales grew.\n\n"
                          "Item 9. Changes in and Disagreements with Accountants on Accounting and\n        Financial Disclosure.\n\nNone.\n"))))))

(deftest mentions-within-a-sentence-test
  (testing "an item or part named in an element of its own within a sentence is no heading"
    (is (= {"1" ["Business" "Widgets, see Item 1A. Risk Factors for more."]
            "1A" ["Risk Factors" "The market may fall, as said in Item 1. Business."]}
           (items-of (html "<p>Item 1. Business</p><p>Widgets, see <span>Item 1A. Risk Factors</span> for more.</p>"
                           "<p>Item 1A. Risk Factors</p><p>The market may fall, as said in <span>Item 1</span><span>. Business.</span></p>"))))
    (is (= {"I-3" ["Market Risk" "See Part II, Item 1A."] "I-4" ["Controls and Procedures" "Effective."]}
           (items-of (html "<p>PART I</p><p>Item 3. Market Risk</p><p>See <span>Part II, Item 1A.</span></p>"
                           "<p>Item 4. Controls and Procedures</p><p>Effective.</p>")
                     :form "10-Q"))))
  (testing "a PART heading, a bullet or a cell before the heading"
    (is (= #{"1" "2" "3"}
           (ids-of (html "<p><span>PART I </span><span>Item 1. Business</span></p><p>Widgets.</p>"
                         "<p><span>•</span> <span>Item 2. Properties</span></p><p>None.</p>"
                         "<table><tr><td>A</td><td><span>Item 3. Legal Proceedings</span></td></tr></table><p>None.</p>"))))))

(deftest mentions-within-a-sentence-plain-text-test
  (testing "an item that begins a line within a sentence is no heading"
    (doseq [before ["For further information, see" "The Notes are included in" "This is discussed in Part II,"
                    "as said in Part II" "The schedule listed in the Index at" "It has other plants (see \""
                    "see Item 6 (Selected Financial Data), and" "<B>as described under</B>"]
            eol ["\n" "\r\n"]]
      (is (= {"1" ["BUSINESS" (str "Widgets.\n" before "\nItem 8 (Financial Statements), and more.")]
              "2" ["PROPERTIES" "One plant."]}
             (items-of (str "ITEM 1. BUSINESS\n\nWidgets.\n" before eol "Item 8 (Financial Statements), and more.\n\n"
                            "ITEM 2. PROPERTIES\n\nOne plant.\n")))
          before)))
  (testing "several lines that begin with a mention"
    (is (= {"10" ["DIRECTORS" "Omitted are Item 10,\nItem 11 \"Executive Compensation,\"\nItem 12 \"Security Ownership,\" and\nItem 13 \"Certain Relationships\"."]}
           (items-of "ITEM 10. DIRECTORS\n\nOmitted are Item 10,\nItem 11 \"Executive Compensation,\"\nItem 12 \"Security Ownership,\" and\nItem 13 \"Certain Relationships\".\n"))))
  (testing "a mention after the section does not replace it"
    (is (= ["OTHER MATTERS" "Shares are listed."]
           ((items-of (str "ITEM 5. OTHER MATTERS\n\nShares are listed.\n\nITEM 14. EXHIBITS\n\n"
                           "A Form 8-K reported information under\nItem 5. \"Other Events\".\n")) "5"))))
  (testing "headings that stay"
    (is (= #{"1" "2" "5" "6" "10" "14"}
           (ids-of (str "PART I\nITEM 1. BUSINESS\nWidgets are sold.\nITEM 2. PROPERTIES\nPlants in Ohio and\n\n"
                        "<PAGE> PART II\nITEM 5. MARKET FOR THE REGISTRANT'S COMMON EQUITY AND\nITEM 6. SELECTED FINANCIAL DATA\nNone.\n"
                        "  - PART III -\nITEM 10. DIRECTORS\nHe said \"no.\"\nITEM 14. EXHIBITS\nNone.\n"))))
    (is (= #{"1" "2" "3"}
           (ids-of "Item 1. Business\n and\nItem 2. Properties\n\nWidgets.\n\nItem 3. Legal Proceedings\n\nNone.\n"))))
  (testing "a part named within a sentence does not begin that part"
    (doseq [mention ["as said in\nPart II, Item 1A." "The rest is in the report.\nPart II of this report has more."]]
      (is (= #{"I-1" "I-2" "II-1"}
             (ids-of (str "PART I - FINANCIAL INFORMATION\n\nItem 1. Financial Statements\n\n" mention "\n\n"
                          "Item 2. Management's Discussion\n\nGood.\n\nPART II - OTHER INFORMATION\n\nItem 1. Legal Proceedings\n\nNone.\n")
                     :form "10-Q"))))))

(def ^:private toc-lines
  "PART I\nItem 6. Selected Financial Data 3\nItem 7. Management's Discussion 4\nItem 8. Financial Statements 9\nItem 14. Exhibits 10\n\n")

(def ^:private body-lines
  (str "ITEM 6. SELECTED FINANCIAL DATA\n\nSales 10.\n\nITEM 7. MANAGEMENT'S DISCUSSION\n\nSales grew.\n\n"
       "ITEM 8. FINANCIAL STATEMENTS\n\nSee page F-1.\n\nITEM 14. EXHIBITS\n\n"))

(deftest headings-out-of-place-test
  (testing "a line of a list of 8-K reports does not replace the section of that number"
    (doseq [stray ["Current Report on Form 8-K, reporting\n   Items 7 and 12.\n\n(c) Exhibits."
                   "Reports on Form 8-K:\n\nItem 7. Press Releases\n\nMay 1."
                   "Income before extraordinary\n  item 7 10,200 9,100"]]
      (is (= {"6" ["SELECTED FINANCIAL DATA" "Sales 10."] "7" ["MANAGEMENT'S DISCUSSION" "Sales grew."]
              "8" ["FINANCIAL STATEMENTS" "See page F-1."] "14" ["EXHIBITS" stray]}
             (items-of (str toc-lines body-lines stray "\n")))
          stray)))
  (testing "several of them"
    (is (= {"6" "Sales 10." "7" "Sales grew." "8" "See page F-1."
            "14" "Item 6. Resignations\n\nMay 1.\n\nItem 7. Exhibits\n\nMay 2."}
           (update-vals (items-of (str toc-lines body-lines "Item 6. Resignations\n\nMay 1.\n\nItem 7. Exhibits\n\nMay 2.\n")) second))))
  (testing "a mention with the title of the item, after a line that ends in a period"
    (is (= ["SELECTED FINANCIAL DATA" "Sales 10."]
           ((items-of (str toc-lines body-lines "The accounting changes of the year are described in \"PART II.\nItem 6: Selected Data, Recent Accounting Changes, Notes.\"\n")) "6"))))
  (testing "a second section with the title of the item stays"
    (doseq [heading ["ITEM 8. FINANCIAL STATEMENTS" "ITEM 8, ITEM 14(a)(1) AND (2)\n\nLIST OF FINANCIAL STATEMENTS" "ITEM 8\nAPPENDIX B\nFINANCIAL STATEMENTS"]]
      (is (str/ends-with? (second ((items-of (str toc-lines body-lines "None.\n\n<PAGE>\n" heading "\n\nBalance sheet.\n")) "8")) "Balance sheet.")
          heading)))
  (testing "sections in an order of their own, and an item that only the table of contents has besides"
    (is (= {"6" "Sales 10." "7" "Sales grew." "8" "Balance sheet." "14" "None."}
           (update-vals (items-of (str toc-lines "ITEM 7. MD&A\n\nSales grew.\n\nITEM 6. DATA\n\nSales 10.\n\nITEM 14. EXHIBITS\n\nNone.\n\nITEM 8. ACCOUNTS\n\nBalance sheet.\n")) second))))
  (testing "HTML"
    (is (= {"6" ["Selected Financial Data" "Sales 10."] "7" ["Management's Discussion" "Sales grew."]
            "15" ["Exhibits" "Reports on Form 8-K:\n\nItem 7. Press Releases\n\nMay 1."]}
           (items-of (html "<p>Item 6. Selected Financial Data</p><p>Sales 10.</p><p>Item 7. Management's Discussion</p><p>Sales grew.</p>"
                           "<p>Item 15. Exhibits</p><p>Reports on Form 8-K:</p><p>Item 7. Press Releases</p><p>May 1.</p>"))))))

(deftest item-numbers-test
  (testing "a longer number is no item"
    (is (= {"11" ["Executive Compensation" "Omitted.\n\nItem 1119 of Regulation AB, Affiliations\n\nNone.\n\nItem 405 of Regulation S-K\n\nNone."]}
           (items-of (html "<p>Item 11. Executive Compensation</p><p>Omitted.</p><p>Item 1119 of Regulation AB, Affiliations</p><p>None.</p>"
                           "<p>Item 405 of Regulation S-K</p><p>None.</p>")))))
  (testing "a number split over two elements"
    (is (= {"1" ["Business" "Widgets."] "16" ["Form 10-K Summary." "None."]}
           (items-of (html "<p>Item 1. Business</p><p>Widgets.</p><p><span>Item 1</span><span>6. Form 10-K Summary.</span></p><p>None.</p>"))))))

;; Tompkins Financial 2010, Choice Hotels 2010: no Item 4, and all after it one less.
(def ^:private shifted-items
  [["1" "Business" "We are a bank."] ["3" "Legal Proceedings" "None pending."]
   ["4" "Market for Registrant's Common Equity" "Our stock is listed."]
   ["5" "Selected Financial Data" "Five years."]
   ["6" "Management's Discussion and Analysis" "Income rose."]
   ["6A" "Quantitative and Qualitative Disclosures About Market Risk" "Rates may rise."]
   ["7" "Financial Statements and Supplementary Data" "Balance sheets."]
   ["8" "Changes in and Disagreements with Accountants" "No changes."]
   ["8A" "Controls and Procedures" "They are effective."]
   ["9" "Directors, Executive Officers and Corporate Governance" "The board."]
   ["13" "Principal Accounting Fees and Services" "The fees."]
   ["14" "Exhibits and Financial Statement Schedules" "The list."]])

(defn- original-id [items]
  (update-vals items (juxt :original-id :text)))

(defn- html-items [items]
  (str "<html><body>"
       (str/join (map (fn [[id title text]] (str "<p>Item " id ". " title "</p><p>" text "</p>")) items))
       "</body></html>"))

(defn- sections-of [doc form & opts]
  (with-redefs [edgar.filing/filing-html (constantly doc)]
    (apply extract/extract-items {:form form} opts)))

(deftest items-with-other-numbers-test
  (let [usual {"1" [nil "We are a bank."] "3" [nil "None pending."] "5" ["4" "Our stock is listed."]
               "6" ["5" "Five years."] "7" ["6" "Income rose."] "7A" ["6A" "Rates may rise."]
               "8" ["7" "Balance sheets."] "9" ["8" "No changes."] "9A" ["8A" "They are effective."]
               "10" ["9" "The board."] "14" ["13" "The fees."] "15" ["14" "The list."]}]
    (testing "HTML"
      (is (= usual (original-id (sections-of (html-items shifted-items) "10-K"))))
      (is (= {"7" ["6" "Income rose."]} (original-id (sections-of (html-items shifted-items) "10-K" :items #{"7"})))))
    (testing "plain text"
      (is (= usual (original-id (sections-of (str/join (map (fn [[id title text]] (str "ITEM " id ". " (str/upper-case title) "\n\n" text "\n\n"))
                                                            shifted-items))
                                             "10-K"))))))
  (testing "a title split over elements and lines"
    (is (= ["6" "Income rose."]
           (get (original-id (sections-of (str "<html><body><p>Item 6. <b>M</b>anagement's\nDiscussion</p><p>Income rose.</p>"
                                               "<p>Item 7. <b>F</b>inancial\nStatements</p><p>Sheets.</p></body></html>") "10-K"))
                "7"))))
  (testing "a number without a known title moves along when its own is taken"
    (is (= {"7" ["6" "Income rose."] "8" ["7" "Sheets."]}
           (original-id (sections-of (html-items [["6" "Management's Discussion and Analysis" "Income rose."] ["7" "Accounts" "Sheets."]]) "10-K")))))
  (testing "the numbers of Form 10-K at the time stay"
    (is (= {"7" [nil "Income rose."] "14" [nil "Effective."] "15" [nil "The fees."] "16" [nil "The list."]}
           (original-id (sections-of (html-items [["7" "Management's Discussion and Analysis" "Income rose."] ["14" "Controls and Procedures" "Effective."]
                                                  ["15" "Principal Accountant Fees" "The fees."] ["16" "Exhibits" "The list."]]) "10-K")))))
  (testing "one other title may be a mistake"
    (is (= #{"7" "12"}
           (set (keys (sections-of (html-items [["7" "Management's Discussion and Analysis" "Income rose."] ["12" "Executive Compensation" "Paid."]]) "10-K"))))))
  (testing "a 10-KSB has numbers of its own"
    (is (= {"6" [nil "Income rose."] "7" [nil "Sheets."]}
           (original-id (sections-of (html-items [["6" "Management's Discussion and Analysis" "Income rose."] ["7" "Financial Statements" "Sheets."]]) "10-KSB"))))))

(deftest contents-with-other-numbers-than-the-body-test
  (let [contents [["1" "Business"] ["5" "Market for Common Equity"] ["6" "Selected Financial Data"] ["7" "Management's Discussion and Analysis"] ["8" "Financial Statements"]]
        body [["1" "Business" "We are a bank."] ["5" "Market for Common Equity" "Our stock is listed."] ["5" "Selected Financial Data" "Five years."]
              ["6" "Management's Discussion and Analysis" "Income rose."] ["8" "Financial Statements" "Balance sheets."]]
        lines (fn [items] (str/join (map (fn [[id title text]] (str "ITEM " id ". " title "\n\n" (when text (str text "\n\n")))) items)))
        expected {"1" [nil "We are a bank."] "5" [nil "Our stock is listed."] "6" ["5" "Five years."] "7" ["6" "Income rose."] "8" [nil "Balance sheets."]}]
    (testing "Item 6 is the MD&A in the body only, and Item 5 is there twice"
      (is (= expected (original-id (sections-of (html-items (concat (map #(conj % "") contents) body)) "10-K"))))
      (is (= expected (original-id (sections-of (str (lines contents) (lines body)) "10-K")))))
    (testing "other numbers in the contents only"
      (is (= {"6" [nil "Five years."] "7" [nil "Income rose."]}
             (original-id (sections-of (html-items [["6" "Management's Discussion and Analysis" ""] ["7" "Financial Statements" ""]
                                                    ["6" "Selected Financial Data" "Five years."] ["7" "Management's Discussion and Analysis" "Income rose."]])
                                       "10-K")))))))

(deftest items-that-want-the-same-number-test
  (testing "Classic Bancshares 2003: 13 are the exhibits, 14 the controls, 15 the fees"
    (is (= {"7" ["6" "Income rose."] "15" ["13" "The list."] "9A" ["14" "Effective."] "14" ["15" "The fees."]}
           (original-id (sections-of (html-items [["6" "Management's Discussion and Analysis" "Income rose."] ["13" "Exhibits" "The list."]
                                                  ["14" "Controls and Procedures" "Effective."] ["15" "Principal Accountant Fees" "The fees."]])
                                     "10-K")))))
  (testing "one number for two items"
    (is (= {"7" ["6" "Income rose."] "11" ["10" "Paid."] "12" ["10" "The owners."] "13" ["12" "None."]}
           (original-id (sections-of (html-items [["6" "Management's Discussion and Analysis" "Income rose."] ["10" "Executive Compensation" "Paid."]
                                                  ["10" "Security Ownership" "The owners."] ["12" "Certain Relationships" "None."]])
                                     "10-K"))))))

(deftest two-items-with-each-others-numbers-test
  (let [mda ["7" "Management's Discussion and Analysis" "Income rose."]
        ids (fn [& items] (original-id (sections-of (html-items items) "10-K")))]
    (testing "2 and 3 swapped, in the body only"
      (is (= {"2" ["3" "An office."] "3" ["2" "None pending."] "7" [nil "Income rose."]}
             (ids ["2" "Properties" ""] ["3" "Legal Proceedings" ""] ["7" "Management's Discussion and Analysis" ""]
                  ["2" "Legal Proceedings" "None pending."] ["3" "Properties" "An office."] mda))))
    (testing "12 is there twice, and 13 are the exhibits"
      (is (= {"7" [nil "Income rose."] "12" [nil "The owners."] "13" ["12" "No loans."] "14" [nil "The fees."] "15" ["13" "The list."]}
             (ids mda ["12" "Security Ownership" "The owners."] ["12" "Certain Relationships" "No loans."]
                  ["13" "Exhibits" "The list."] ["14" "Principal Accountant Fees" "The fees."]))))
    (testing "two titles that have nothing to do with each other stay"
      (is (= {"3" [nil "An office."] "7" [nil "Income rose."] "12" [nil "Paid."]}
             (ids ["3" "Properties" "An office."] mda ["12" "Executive Compensation" "Paid."]))))
    (testing "statements of a 10-Q in the financial statements of a 10-K"
      (is (= #{"1" "7" "8"}
             (set (keys (ids ["1" "Business" "We are a bank."] mda ["8" "Financial Statements" "Sheets."]
                             ["1" "Financial Statements" "More sheets."]))))))))

(deftest comments-in-headings-test
  (testing "Continental Airlines 2010: a comment is not the title"
    (is (= {"1" {:title "Business." :text "We fly." :method :html-heading-boundaries}}
           (sections-of "<html><body><p>Item 1. <a name=\"Business\"><!--EFPlaceholder--></a>Business.</p><p>We fly.</p></body></html>" "10-K")))))

(deftest heading-without-space-test
  (testing "Harris & Harris 2009: \"Item7.\" in a table cell"
    (is (= {"6" "Five years." "7" "Income rose."}
           (update-vals (sections-of (str "<html><body><p>Item 6. Selected Financial Data</p><p>Five years.</p>"
                                          "<table><tr><td>Item7.</td><td>Management's Discussion and Analysis</td></tr></table>"
                                          "<p>Income rose.</p></body></html>") "10-K")
                        :text))))
  (testing "plain text"
    (is (= {"6" "Five years." "7" "Income rose."}
           (update-vals (sections-of "ITEM 6. SELECTED FINANCIAL DATA\n\nFive years.\n\nITEM7. MANAGEMENT'S DISCUSSION AND ANALYSIS\n\nIncome rose.\n" "10-K")
                        :text)))))

(deftest contents-in-a-div-test
  (testing "the element around a table of contents is not the heading of Item 1"
    (is (= "We are a bank."
           (:text (get (sections-of (str "<html><body><div><table>"
                                         (str/join (map (fn [[id title]] (str "<tr><td>Item " id ". " title "</td><td>5</td></tr>")) shifted-items))
                                         "</table></div>"
                                         (subs (html-items shifted-items) 12))
                                    "10-K") "1"))))))

(deftest item-one-spellings-test
  (let [rest-of "<p>Widgets.</p><p>Item 1A. Risk Factors</p><p>Rain.</p>"
        item-1 (fn [heading] (get (items-of (html heading rest-of)) "1"))]
    (testing "a letter for the number, a period after \"Item\", \"Item No.\""
      (is (= ["Business." "Widgets."] (item-1 "<p>Item I. Business.</p>")))
      (is (= ["BUSINESS" "Widgets."] (item-1 "<p>ITEM l. BUSINESS</p>")))
      (is (= ["BUSINESS AND PROPERTIES" "Widgets."] (item-1 "<p>ITEM I and 2. BUSINESS AND PROPERTIES</p>")))
      (is (= ["Business" "Widgets."] (item-1 "<p>Item. 1 Business</p>")))
      (is (= ["Description of Business" "Widgets."] (item-1 "<p>Item No. 1 Description of Business</p>"))))
    (testing "only before the title of an Item 1"
      (is (nil? (item-1 "<p>Item I of this report is short.</p>"))))
    (testing "plain text"
      (is (= {"1" ["BUSINESS" "Widgets."] "2" ["PROPERTIES" "One plant."]}
             (items-of "ITEM I. BUSINESS\n\nWidgets.\n\nITEM 2. PROPERTIES\n\nOne plant.\n")))
      (is (= {"1" ["Business" "Widgets."] "1A" ["Risk Factors" "Rain."]}
             (items-of "Item No. 1 Business\n\nWidgets.\n\nItem No. 1A - Risk Factors\n\nRain.\n"))))))

(deftest part-before-the-heading-test
  (let [rest-of "<p>Widgets.</p><p>Item 1A. Risk Factors</p><p>Rain.</p>"]
    (testing "Dow 2008, Union Bankshares 2008, Cellco 2003: PART I in the element of the heading"
      (doseq [heading ["<div><font><a name=\"i1\">PART I, Item 1. Business</a>.</font></div>"
                       "<p><b>Part I&#150;Item 1 Business</b></p>"
                       "<table><tr><td><b><font>PART I<br> Item 1. </font><i><font>Business</font></i></b></td></tr></table>"
                       "<table><tr><td><b>Part&#160;I.&#160;Item&#160;1.</b></td><td><b>Business</b></td></tr></table>"]]
        (is (= "Widgets." (second (get (items-of (html heading rest-of)) "1"))) heading)))
    (testing "a sentence about the part is no heading (Entergy 2008)"
      (is (= #{"1A"} (ids-of (html "<p>Part I, Item 1 is continued on page 188.</p>" rest-of)))))
    (testing "in a 10-Q the part counts"
      (is (= {"I-1" ["Financial Statements" "Balance sheets."] "II-1" ["Legal Proceedings" "None."]}
             (items-of (html "<p>PART I - Item 1. Financial Statements</p><p>Balance sheets.</p>"
                             "<p>PART II. Item 1. Legal Proceedings</p><p>None.</p>")
                       :form "10-Q"))))))

(deftest headings-in-other-elements-test
  (let [rest-of "<p>Widgets.</p><p>Item 1A. Risk Factors</p><p>Rain.</p>"]
    (testing "NVE 2008: the heading is bold text after a line break in a large element"
      (is (= {"1" ["BUSINESS." "In General\nWidgets."] "1A" ["RISK FACTORS." "Rain."]}
             (items-of (html "<div>We make forward-looking statements, see Item 1A of this Report.<br><br>"
                             "<b><a name=\"i1\">ITEM 1. BUSINESS.</a></b><br><b>In General</b><br>Widgets.<br><br>"
                             "<b>ITEM 1A. RISK FACTORS.</b><br>Rain.</div>")))))
    (testing "but not within a sentence"
      (is (= ["Business" "Widgets, as said in Item 1A of this report."]
             (get (items-of (html "<p>Item 1. Business</p><p>Widgets, as said in <b>Item 1A</b> of this report.</p>"
                                  "<p>Item 1A. Risk Factors</p><p>Rain.</p>"))
                  "1"))))
    (testing "New York Community 2009: \"Item\" and the number in two cells"
      (is (= ["BUSINESS" "Widgets."]
             (get (items-of (html "<table><tr><td><b>ITEM</b></td><td><b>1. BUSINESS </b></td></tr></table>" rest-of)) "1"))))
    (testing "FactSet 2004: an anchor and a line break within the word"
      (is (= ["BUSINESS" "Widgets."]
             (get (items-of (html "<p><b>I\n<a name=\"tx\"></a>TEM 1. BUSINESS </b></p>" rest-of)) "1"))))))

(deftest continued-page-headers-test
  (testing "ADM 2008: a page header with \"(Continued)\" on the next line of the source begins no section"
    (let [header (fn [title] (str "<div><table><tr><td><div><font>Item\n 1.</font></div></td>"
                                  "<td><div><font>" title "</font></div></td></tr></table></div>"))]
      (is (= ["BUSINESS" "Widgets.\n\nItem 1A, “Risk Factors,” and Item 2, “Properties,” have information relating to the foreign operations.\n\nItem 1. BUSINESS (Continued)\n\nMore widgets."]
             (get (items-of (html (header "BUSINESS") "<p>Widgets.</p>"
                                  "<div>Item 1A,\n“Risk Factors,” and Item 2, “Properties,” have information relating to the foreign operations.</div>"
                                  (header "BUSINESS\n (Continued)") "<p>More widgets.</p>"
                                  "<p>Item 1A. Risk Factors</p><p>Rain.</p>"))
                  "1"))))))

(deftest one-heading-over-two-items-test
  (testing "Walter Energy 2008: the section is that of the first item"
    (is (= {"1" "Coal.\n\nRain." "2" "Mines."}
           (update-vals (items-of (html "<p>Item 1. Description of Business and</p><p>Item 1A. Risk Factors</p>"
                                        "<p>Coal.</p><p>Rain.</p><p>Item 2. Properties</p><p>Mines.</p>"))
                        second)))))

(deftest item-one-without-a-heading-test
  (let [toc (str "<table><tr><td>PART I</td></tr><tr><td>Item 1. Business</td><td>3</td></tr>"
                 "<tr><td>Item 1A. Risk Factors</td><td>9</td></tr><tr><td>Item 2. Properties</td><td>12</td></tr>"
                 "<tr><td>PART II</td></tr><tr><td>Item 5. Market</td><td>14</td></tr></table>")
        business (str/join (repeat 40 "<p>We make widgets of many kinds and sell them everywhere.</p>"))
        rest-of "<p>Item 1A. Risk Factors</p><p>Rain.</p><p>Item 2. Properties</p><p>One plant.</p>"
        item-1 (fn [doc & opts] (get (apply items-of doc opts) "1"))]
    (testing "Thoratec 2008: PART I and \"BUSINESS\", no item number"
      (let [[title text] (item-1 (html toc "<p>PART I</p><p>BUSINESS</p>" business rest-of))]
        (is (= "BUSINESS" title))
        (is (str/starts-with? text "We make widgets"))
        (is (str/ends-with? text "everywhere."))))
    (testing "Numerex 2008: in one line"
      (is (= "BUSINESS" (first (item-1 (html toc "<p>PART I. BUSINESS</p>" business rest-of))))))
    (testing "Forrester 2008: PART I alone; the title is blank"
      (let [[title text] (item-1 (html toc "<p>PART I</p><p>General</p>" business rest-of) :remove-tables? true)]
        (is (= "" title))
        (is (str/starts-with? text "General\n\nWe make widgets"))))
    (testing "not when Item 1 has a heading, or when little text follows"
      (is (= ["Business" "Widgets."]
             (item-1 (html toc "<p>PART I</p>" business "<p>Item 1. Business</p><p>Widgets.</p>" rest-of))))
      (is (= "3" (second (item-1 (html toc "<p>PART I</p><p>Note.</p>" rest-of))))))))

(deftest html-without-an-html-tag-test
  (testing "G-III 2008: a page that begins with a <div> is HTML"
    (is (= {"1" ["Business" "Widgets."] "2" ["Properties" "One plant."]}
           (items-of "<div><p><font>Item 1. Business</font></p><p>Widgets.</p></div>\n<p>Item 2. Properties</p><p>One plant.</p>"))))
  (testing "a real table makes it HTML"
    (is (nil? (text/preformatted "<html><body><pre>ITEM 1. BUSINESS</pre><table border=\"1\"><tr><td>1</td></tr></table></body></html>")))
    (is (some? (text/preformatted "<html><body><pre>ITEM 1. BUSINESS\n<TABLE>\n<S> <C>\nSales 10\n</TABLE>\n</pre></body></html>"))))
  (testing "AMREP 2008: plain text in <pre> is read as plain text"
    (let [items (sections-of (str "<HTML>\n<HEAD>\n<TITLE>10-K</TITLE>\n</HEAD>\n<BODY>\n<PRE>\n\n<b>ITEM 1. BUSINESS</b>\n\n"
                                  "Widgets &amp; more.\n\nITEM 2. PROPERTIES\n\nOne plant.\n</PRE>\n</BODY>\n</HTML>\n") "10-K")]
      (is (= {"1" "Widgets & more." "2" "One plant."} (update-vals items :text)))
      (is (every? #(= :plain-text-regex (:method %)) (vals items))))))

(deftest enumerated-mentions-plain-text-test
  (testing "Curtiss-Wright 1998: \"(a) Item 1. Business, (b)\" above the line"
    (let [items (sections-of (str "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS\n\nSee the annual report.\n\n"
                                  "ITEM 8. FINANCIAL STATEMENTS\n\nStatements in this report include those contained in (a) Item 1. Business, (b)\n"
                                  "Item 7. Management's Discussion and Analysis of Financial Condition and Results\nof Operations and (c) the notes.\n") "10-K")]
      (is (= "See the annual report." (get-in items ["7" :text])))
      (is (str/ends-with? (get-in items ["8" :text]) "(c) the notes.")))))

(deftest short-sections-test
  (testing "a section on the line of its heading"
    (is (= {"1B" ["Unresolved Staff Comments" "None"]
            "3" ["Legal Proceedings" "Not applicable."]
            "4" ["Mine Safety Disclosures" "N/A"]
            "10" ["Directors, Executive Officers and Corporate Governance" "(Note 2)"]
            "11" ["Executive Compensation" "Pages 12-15"]}
           (items-of (html "<p>Item 1B. Unresolved Staff Comments — None</p><p>Item 3. Legal Proceedings Not applicable.</p>"
                           "<p>Item 4. Mine Safety Disclosures N/A</p><p>Item 10. Directors, Executive Officers and Corporate Governance (Note 2)</p>"
                           "<p>Item 11. Executive Compensation Pages 12-15</p>"))))
    (is (= {"6" ["SELECTED FINANCIAL DATA" "Not applicable."] "8" ["Financial Statements" "FS-1"]}
           (items-of "Item 6.  SELECTED FINANCIAL DATA Not applicable.\nItem 8.  Financial Statements......... FS-1\n"))))
  (testing "a section in the element of its heading"
    (let [release "On December 15, 2026, Widgets Inc. issued a press release that provided its guidance for the full year 2027."]
      (is (= {"7.01" ["Regulation FD Disclosure." release]
              "9.01" ["Financial Statements and Exhibits." "(d) Exhibits\n\nExhibit 99.1 Press Release"]}
             (items-of (html "<div><div>Item 7.01. Regulation FD Disclosure.</div><div>" release "</div></div>"
                             "<div><div>Item 9.01. Financial Statements and Exhibits.</div><div>(d) Exhibits</div><div>Exhibit 99.1 Press Release</div></div>")
                       :form "8-K")))
      (testing "also when its table is left out"
        (is (= {"9.01" ["Financial Statements and Exhibits." "(d) Exhibits"]}
               (items-of (html "<div><div>Item 9.01. Financial Statements and Exhibits.</div><div>(d) Exhibits</div>"
                               "<table><tr><td>Exhibit 99.1</td><td>" release "</td></tr></table></div>")
                         :form "8-K" :remove-tables? true))))
      (testing "also when it is long"
        (is (= {"7.01" ["Regulation FD Disclosure" (str release " " release)]}
               (items-of (html "<div>Item 7.01 Regulation FD Disclosure<br><br>" release " " release "</div>") :form "8-K"))))))
  (testing "a title that is long, reserved or of earlier years"
    (is (= {"4" ["Submission of Matters to a Vote of Security Holders" "None."]
            "5" ["MARKET FOR REGISTRANT'S COMMON EQUITY, RELATED STOCKHOLDER MATTERS" "None."]
            "6" ["[Reserved]" ""]
            "9A" ["Controls and Procedures" "Effective."]}
           (items-of (html "<p>Item 4.</p><p>Submission of Matters to a Vote of Security Holders</p><p>None.</p>"
                           "<p>Item 5. MARKET FOR REGISTRANT'S COMMON EQUITY,<br>RELATED STOCKHOLDER MATTERS</p><p>None.</p>"
                           "<p>Item 6.</p><p>[Reserved]</p><p>Item 9A. — Controls and Procedures</p><p>Effective.</p>"))))))

(deftest part-headings-test
  (testing "the heading of the next part is not the end of an item"
    (is (= {"4" ["Mine Safety Disclosures" "None.\n\n21"] "5" ["Market for Common Equity" "NYSE."]}
           (items-of (html "<p>Item 4. Mine Safety Disclosures</p><p>None.</p><p>21</p><p>PART II</p>"
                           "<p>Item 5. Market for Common Equity</p><p>NYSE.</p>"))
           (items-of (str "ITEM 4. Mine Safety Disclosures\n\nNone.\n\n21\n\n            PART II\n            -------\n\n"
                          "ITEM 5. Market for Common Equity\n\nNYSE.\n"))))
    (is (= {"I-4" ["Controls and Procedures" "Effective."] "II-1" ["Legal Proceedings" "None."]}
           (items-of (html "<p>PART I</p><p>Item 4. Controls and Procedures</p><p>Effective.</p><p>PART II - OTHER INFORMATION</p>"
                           "<p>Item 1. Legal Proceedings</p><p>None.</p>")
                     :form "10-Q"))))
  (testing "a sentence that ends with a part stays whole"
    (is (= {"10" ["Directors" "The information on directors is incorporated by reference into\nPart III."] "11" ["Executive Compensation" "None."]}
           (items-of "ITEM 10. Directors\n\nThe information on directors is incorporated by reference into\nPart III.\n\nITEM 11. Executive Compensation\n\nNone.\n")))))

(deftest mentions-with-a-dash-or-notes-plain-text-test
  (testing "0001067419-04-000018"
    (let [items (items-of (str "ITEM 1. BUSINESS\n\nWe own land.\n\nITEM 6. SELECTED FINANCIAL DATA\n\nSales 1 2 3\n\n"
                               "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS\n\n"
                               "RESULTS MAY DIFFER, DEPENDING UPON FACTORS THAT INCLUDE THOSE DESCRIBED IN PART I -\n"
                               "ITEM 1 \"BUSINESS - RISK FACTORS.\"\n\nRents rose.\n\n"
                               "Item 6--Selected Financial Data and Notes 18 and 19 to our Consolidated\n"
                               "Financial Statements further discuss these restatements and their specific\nimpact.\n\n"
                               "ITEM 8. FINANCIAL STATEMENTS\n\nNone.\n"))]
      (is (= "We own land." (second (items "1"))))
      (is (= "Sales 1 2 3" (second (items "6"))))
      (is (str/ends-with? (second (items "7")) "impact.")))))

(deftest remove-tables-plain-text-test
  (let [filing "ITEM 1. BUSINESS\n\nWidgets.\n<TABLE>\n<S>   <C>\nSales  10\n</TABLE>\nMore widgets.\n\nITEM 2. PROPERTIES\n\nNone.\n"]
    (is (= {"1" ["BUSINESS" "Widgets.\n\nMore widgets."] "2" ["PROPERTIES" "None."]}
           (items-of filing :remove-tables? true)))
    (is (str/includes? (second ((items-of filing) "1")) "Sales  10"))))

(deftest page-breaks-plain-text-test
  (let [filing (str "ITEM 1. BUSINESS\n\nThe Group provides a broad range of products to large and private banking\n \n"
                    "                  2\n<PAGE>\n \ncustomers. It is one of the leading banks.\n\n<TABLE>\n<S>   <C>\nSales  10\n</TABLE>\n\n"
                    "ITEM 2. PROPERTIES\n\nOne plant.\n\n                  3\n<PAGE>\n\nITEM 3. LEGAL PROCEEDINGS\n\nNone.\n")]
    (testing "no SGML tags and page numbers in the text, and a paragraph that runs over a page is in one piece"
      (is (= {"1" ["BUSINESS" (str "The Group provides a broad range of products to large and private banking\n"
                                   "customers. It is one of the leading banks.\n\nSales  10")]
              "2" ["PROPERTIES" "One plant."]
              "3" ["LEGAL PROCEEDINGS" "None."]}
             (items-of filing))))))

(deftest repeated-headings-plain-text-test
  (let [text (str "ITEM 1. BUSINESS\nWe make widgets.\n\n<PAGE>\nITEM 1. BUSINESS (Continued)\n"
                  "We sell them.\n\n<PAGE>\nITEM 1. BUSINESS\nWe repair them.\n\n"
                  "ITEM 8. FINANCIAL STATEMENTS\nIndex.\n\n"
                  "ITEM 1. FINANCIAL STATEMENTS\nBalance sheet.\n")
        items (#'extract/extract-items-text text (set (keys extract/items-10k)) {:items-map extract/items-10k})]
    (is (= #{"1" "8"} (set (keys items))))
    (is (= "BUSINESS" (get-in items ["1" :title])))
    (is (str/starts-with? (get-in items ["1" :text]) "We make widgets."))
    (is (str/ends-with? (get-in items ["1" :text]) "We repair them."))
    (is (str/ends-with? (get-in items ["8" :text]) "Balance sheet."))))

(deftest leading-text-test
  (let [node-text text/node-text
        leading-text @#'extract/leading-text
        node {:tag :div :content ["\u00A0 Item" {:tag :b :content ["\u00A01. "]} nil
                                  {:tag :p :content ["Business  " {:tag :i :content ["and more"]}]}]}]
    (testing "all of the text when it is short"
      (is (= (node-text node) (leading-text node 500))))
    (testing "otherwise its start, counted in non-blank characters"
      (doseq [n (range 1 21)
              :let [start (leading-text node n)]]
        (is (str/starts-with? (node-text node) start))
        (is (= n (count (str/replace start #"\s" ""))))))))

(deftest lettered-item-spellings-test
  ;; Regression: "Item 1.A." and "Item 1(A)." were read as item 1 and replaced it.
  (doseq [spelling ["Item 1A." "Item 1a." "Item&nbsp;1.A." "ITEM&#160;1(A)." "Item 1A"]]
    (is (= {"1" ["Business" "We make widgets."] "1A" ["Risk Factors" "Widgets may break."]}
           (items-of (html "<p>Item 1. Business</p><p>We make widgets.</p>"
                           "<p>" spelling " Risk Factors</p><p>Widgets may break.</p>")))
        spelling))
  (testing "a paragraph (a) after the number is not a letter"
    (is (= {"1" ["(a) General Development of Business" "We make widgets."]}
           (items-of (html "<p>Item 1. (a) General Development of Business</p><p>We make widgets.</p>"))))))

(deftest combined-heading-test
  (testing "returned under the first item"
    (doseq [heading ["Items 1 and 2. Business and Properties"
                     "Items 1. and 2. Business and Properties"
                     "Items&nbsp;1. and\n      2. Business and Properties"
                     "ITEMS 1 &amp; 2. Business and Properties"
                     "Item&nbsp;1 and Item&nbsp;2. Business and Properties"
                     "Items 1, 1A and 2 – Business and Properties"]]
      (is (= {"1" ["Business and Properties" "We drill."] "3" ["Legal Proceedings" "None."]}
             (items-of (html "<p>" heading "</p><p>We drill.</p>"
                             "<p>Item 3. Legal Proceedings</p><p>None.</p>")))
          heading)))
  (testing "split between the cells of a table"
    (doseq [remove? [true false]]
      (is (= {"1" ["BUSINESS AND PROPERTIES" "We drill."]}
             (items-of (html (heading-table "ITEMS&nbsp;1.&nbsp;&nbsp;AND"
                                            "2.&nbsp;&nbsp;</U><U>BUSINESS AND PROPERTIES")
                             "<p>We drill.</p>")
                       :remove-tables? remove?)))))
  (testing "in plain text"
    (is (= {"1" ["Business and Properties" "We drill."] "3" ["LEGAL PROCEEDINGS" "None."]}
           (items-of (str "ITEMS 1 AND 2. Business and Properties\nWe drill.\n"
                          "ITEM 3. LEGAL PROCEEDINGS\nNone.\n"))))
    (testing "but not across lines"
      (is (= {"1" ["BUSINESS" "2 plants."]} (items-of "ITEM 1. BUSINESS\n2 plants.\n")))
      (is (= {} (items-of "ITEMS 1 AND\n2 plants.\n")))))
  (testing "a list of items and paragraphs is not a heading"
    (is (= {"14" ["EXHIBITS" "Items 5, 6, 8, 14(a) (1) and (2), and 14(c)\nExhibit list."]}
           (items-of (str "ITEM 14. EXHIBITS\nItems 5, 6, 8, 14(a) (1) and (2), and 14(c)\n"
                          "Exhibit list.\n")))))
  (testing "prose that starts with \"Items 7 and 8 of\" is not a heading"
    (is (nil? (re-find extract/item-pattern "Items 7 and 8 of this report describe")))
    (is (= {"1" ["BUSINESS" "See also\nItems 7 and 8 of this report."]}
           (items-of "ITEM 1. BUSINESS\nSee also\nItems 7 and 8 of this report.\n")))))

(deftest heading-tags-and-dashes-test
  (is (= {"1" ["BUSINESS." "Founded in 1883."] "2" ["Properties" "Stores."]}
         (items-of (html "<h6><b><font>ITEM 1.</font></b><font>&#160;&#160;&#160; </font>BUSINESS.</h6>"
                         "<p>Founded in 1883.</p><p>Item 2 – Properties</p><p>Stores.</p>")))))

;;; ---------------------------------------------------------------------------
;;; extract-items with remove-tables? option (mock filing)
;;; ---------------------------------------------------------------------------

(def ^:private mock-filing-html
  "<html><body>
     <h2>Item 1A. Risk Factors</h2>
     <p>Competition is intense.</p>
     <table><tr><th>Risk</th><th>Impact</th></tr><tr><td>Currency</td><td>High</td></tr></table>
     <p>We face regulatory risk.</p>
     <h2>Item 7. Management's Discussion and Analysis</h2>
     <p>Revenue grew 10% to $394 billion.</p>
   </body></html>")

(deftest extract-items-via-mock-filing-test
  (let [mock-filing {:form "10-K" :_html mock-filing-html}
        ;; Patch filing-html to use our fixture
        result (with-redefs [edgar.filing/filing-html (fn [_] mock-filing-html)]
                 (extract/extract-items mock-filing :items #{"1A" "7"}))]
    (testing "returns a map with both items"
      (is (= #{"1A" "7"} (set (keys result)))))
    (testing "item 1A text contains risk content"
      (let [text (get-in result ["1A" :text])]
        (is (str/includes? text "Competition"))))
    (testing "item 7 text contains financial content"
      (let [text (get-in result ["7" :text])]
        (is (str/includes? text "Revenue"))))
    (testing "method is :html-heading-boundaries"
      (is (every? #(= :html-heading-boundaries (:method %)) (vals result))))))

(def mock-10q-html
  "<html><body>
   <h2>Item I-1. Financial Statements</h2>
   <p>Quarterly balance sheet and income statement.</p>
   <h2>Item I-2. Management's Discussion and Analysis</h2>
   <p>Revenue increased 12% year-over-year.</p>
   <h2>ITEM II-1A. Risk Factors</h2>
   <p>We face significant market risks.</p>
   <h2>Item II-6. Exhibits</h2>
   <p>See exhibit index.</p>
  </body></html>")

(deftest extract-items-10q-normalized-ids-test
  (testing "explicit correct 10-Q ids"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-10q-html)]
                   (extract/extract-items {:form "10-Q"} :items #{"I-1" "II-1A"}))]
      (is (= #{"I-1" "II-1A"} (set (keys result))))
      (is (str/includes? (get-in result ["I-1" :text]) "balance sheet"))
      (is (str/includes? (get-in result ["II-1A" :text]) "risk"))))
  (testing "lower-case user-supplied 10-Q ids are normalized"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-10q-html)]
                   (extract/extract-items {:form "10-Q"} :items #{"i-1" "ii-1a"}))]
      (is (= #{"I-1" "II-1A"} (set (keys result))))))
  (testing "no :items extracts all 10-Q sections"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-10q-html)]
                   (extract/extract-items {:form "10-Q"}))]
      (is (= #{"I-1" "I-2" "II-1A" "II-6"} (set (keys result)))))))

;; Real 10-Q layout: "Item 1." appears in both parts, distinguished only by
;; the preceding PART heading; a table of contents repeats the headings.
(def ^:private real-10q-html
  "<html><body>
   <table>
    <tr><td>Part I</td></tr>
    <tr><td>Item 1.</td><td>Financial Statements</td><td>1</td></tr>
    <tr><td>Item 2.</td><td>Management's Discussion and Analysis</td><td>10</td></tr>
    <tr><td>Item 3.</td><td>Quantitative and Qualitative Disclosures About Market Risk</td><td>15</td></tr>
    <tr><td>Item 4.</td><td>Controls and Procedures</td><td>16</td></tr>
    <tr><td>Part II</td></tr>
    <tr><td>Item 1.</td><td>Legal Proceedings</td><td>17</td></tr>
    <tr><td>Item 1A.</td><td>Risk Factors</td><td>17</td></tr>
    <tr><td>Item 6.</td><td>Exhibits</td><td>20</td></tr>
   </table>
   <p>PART I — FINANCIAL INFORMATION</p>
   <p>Item 1. Financial Statements</p>
   <p>Condensed consolidated balance sheets.</p>
   <p>Item 2. Management's Discussion and Analysis of Financial Condition and Results of Operations</p>
   <p>Net sales increased during the quarter.</p>
   <p>Item 3. Quantitative and Qualitative Disclosures About Market Risk</p>
   <p>No material changes.</p>
   <p>Item 4. Controls and Procedures</p>
   <p>Controls are effective.</p>
   <p>PART II — OTHER INFORMATION</p>
   <p>Item 1. Legal Proceedings</p>
   <p>Litigation matters.</p>
   <p>Item 1A. Risk Factors</p>
   <p>Updated risk factors.</p>
   <p>Item 6. Exhibits</p>
   <p>Exhibit index.</p>
  </body></html>")

(deftest extract-items-10q-part-tracking-test
  (let [extract (fn [& opts]
                  (with-redefs [edgar.filing/filing-html (fn [_] real-10q-html)]
                    (apply extract/extract-items {:form "10-Q"} opts)))
        result (extract)]
    (testing "Part I and Part II items with the same number both survive"
      (is (= #{"I-1" "I-2" "I-3" "I-4" "II-1" "II-1A" "II-6"} (set (keys result)))))
    (testing "bodies come from the body headings, not the table of contents"
      (is (= "Condensed consolidated balance sheets." (get-in result ["I-1" :text])))
      ;; PART headings are not section boundaries, so the Part II heading
      ;; trails the last Part I item (as "PART II" trails 10-K Item 4)
      (is (str/starts-with? (get-in result ["I-4" :text]) "Controls are effective."))
      (is (= "Litigation matters." (get-in result ["II-1" :text])))
      (is (= "Updated risk factors." (get-in result ["II-1A" :text])))
      (is (= "Exhibit index." (get-in result ["II-6" :text]))))
    (testing "I-2 is MD&A"
      (let [mdna (with-redefs [edgar.filing/filing-html (fn [_] real-10q-html)]
                   (extract/extract-item {:form "10-Q"} "I-2"))]
        (is (str/starts-with? (:title mdna) "Management's Discussion"))
        (is (= "Net sales increased during the quarter." (:text mdna)))))
    (testing "user-supplied ids are normalized"
      (is (= "Net sales increased during the quarter."
             (:text (with-redefs [edgar.filing/filing-html (fn [_] real-10q-html)]
                      (extract/extract-item {:form "10-Q"} "i 2")))))
      (is (= #{"II-1A"} (set (keys (extract :items #{"ii-1a"}))))))
    (testing "10-Q/A uses the same part-prefixed ids"
      (is (contains? (with-redefs [edgar.filing/filing-html (fn [_] real-10q-html)]
                       (extract/extract-items {:form "10-Q/A"}))
                     "II-1A")))
    (testing "10-K extraction does not prefix ids with the part, nor take the items for others"
      (is (= #{"1" "2" "3" "4" "1A" "6"}
             (set (keys (with-redefs [edgar.filing/filing-html (fn [_] real-10q-html)]
                          (extract/extract-items {:form "10-K"})))))))))

(def ^:private mock-8k-html
  "<html><body>
   <p>Item 5.07</p><p>Submission of Matters to a Vote of Security Holders.</p>
   <p>The annual meeting was held.</p>
   <p>Item 9.01</p><p>Financial Statements and Exhibits.</p>
   <p>Exhibit 104.</p>
  </body></html>")

(deftest extract-items-8k-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-8k-html)]
                 (extract/extract-items {:form "8-K"}))]
    (is (= #{"5.07" "9.01"} (set (keys result))))
    (is (str/includes? (get-in result ["5.07" :text]) "annual meeting"))
    (is (not (str/includes? (get-in result ["5.07" :text]) "Exhibit 104")))))

(deftest extract-items-remove-tables-mock-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-filing-html)]
                 (extract/extract-items {:form "10-K"} :items #{"1A"} :remove-tables? true))]
    (testing "table content is absent when remove-tables? true"
      (let [text (get-in result ["1A" :text])]
        (is (not (str/includes? text "Currency")))
        (is (not (str/includes? text "Impact")))))
    (testing "paragraph text remains with remove-tables? true"
      (let [text (get-in result ["1A" :text])]
        (is (str/includes? text "Competition"))))))

(deftest extract-item-single-mock-test
  (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-filing-html)]
                 (extract/extract-item {:form "10-K"} "7"))]
    (testing "returns a single item map"
      (is (map? result)))
    (testing "has :title :text :method keys"
      (is (contains? result :title))
      (is (contains? result :text))
      (is (contains? result :method)))
    (testing "item 7 text contains revenue content"
      (is (str/includes? (get result :text "") "Revenue")))))

;;; ---------------------------------------------------------------------------
;;; Plain-text fixture loaded from file
;;; ---------------------------------------------------------------------------

(def ^:private fixture-text
  (slurp (io/resource "fixtures/10k_plaintext.txt")))

(def ^:private all-10k-ids (set (keys extract/items-10k)))

(deftest extract-items-text-test
  (let [f #'edgar.extract/extract-items-text
        result (f fixture-text all-10k-ids)]
    (testing "returns a map"
      (is (map? result)))
    (testing "finds item 1"
      (is (contains? result "1")))
    (testing "item 1 method is :plain-text-regex"
      (is (= :plain-text-regex (get-in result ["1" :method]))))
    (testing "item 1 text contains business content"
      (is (str/includes? (get-in result ["1" :text]) "widgets")))
    (testing "all found items have :title :text :method"
      (is (every? #(and (contains? % :title)
                        (contains? % :text)
                        (contains? % :method))
                  (vals result))))))

(deftest extract-items-text-heading-exclusion-test
  ;; Regression test for Issue #12:
  ;; Previously :text started at (:start match) — the match start position —
  ;; so the "ITEM X. TITLE" heading line was included in :text.
  ;; Fixed: :text starts at (:end match) — after the matched heading —
  ;; consistent with the HTML path where heading nodes are excluded.
  (let [f #'edgar.extract/extract-items-text
        text "ITEM 1. BUSINESS\nAcme Corp makes widgets.\n\nITEM 1A. RISK FACTORS\nCompetition is intense.\n\nITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS\nRevenue grew 10%."
        result (f text all-10k-ids)]
    (testing "item 1 :text does NOT start with the heading line"
      (let [body (get-in result ["1" :text])]
        (is (some? body))
        (is (not (str/starts-with? (str/triml body) "ITEM"))
            ":text must not begin with 'ITEM 1. BUSINESS'")
        (is (not (re-find #"(?i)^item\s+1" (str/triml body)))
            "heading text must be absent from body")))
    (testing "item 1 :text contains only body content"
      (is (= "Acme Corp makes widgets." (get-in result ["1" :text]))))
    (testing "item 1A :text does NOT include its heading"
      (is (= "Competition is intense." (get-in result ["1A" :text]))))
    (testing "item 7 :text does NOT include its heading"
      (is (= "Revenue grew 10%." (get-in result ["7" :text]))))
    (testing ":title is populated from the whole heading line, punctuation included"
      (is (= "BUSINESS" (get-in result ["1" :title])))
      (is (= "RISK FACTORS" (get-in result ["1A" :title])))
      (is (= "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS"
             (get-in result ["7" :title]))))))

(deftest extract-items-text-fixture-content-test
  (let [f #'edgar.extract/extract-items-text
        result (f fixture-text all-10k-ids)]
    (testing "finds exactly the items present in the fixture"
      (is (= #{"1" "1A" "2" "7" "7A" "8"} (set (keys result)))))
    (testing "item 1A text contains risk content"
      (is (str/includes? (str/lower-case (get-in result ["1A" :text])) "risk")))
    (testing "item 2 text is the properties section only"
      (is (= "The company owns offices in New York and San Francisco."
             (get-in result ["2" :text]))))
    (testing "item 7 (heading with an apostrophe) is found with its full title"
      (is (= "MANAGEMENT'S DISCUSSION AND ANALYSIS" (get-in result ["7" :title])))
      (is (str/starts-with? (get-in result ["7" :text]) "Revenue for fiscal year 2023"))
      (is (not (str/includes? (get-in result ["7" :text]) "interest rate"))
          "item 7 must stop at the item 7A heading"))
    (testing "only the requested ids are returned, with full-document boundaries"
      (let [only-7 (f fixture-text #{"7"})]
        (is (= #{"7"} (set (keys only-7))))
        (is (= (get result "7") (get only-7 "7")))))))

(deftest extract-items-text-prose-lines-test
  (testing "a wrapped prose line starting with \"Item 7 of ...\" is not a heading"
    (let [f #'edgar.extract/extract-items-text
          text (str "ITEM 1. BUSINESS\nApple designs computers. See Part II,\n"
                    "Item 7 of this Form 10-K under the heading \"Net Sales,\" for details.\n"
                    "More business text.\n\n"
                    "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS\nNet sales rose.")
          result (f text all-10k-ids)]
      (is (= #{"1" "7"} (set (keys result))))
      (is (str/includes? (get-in result ["1" :text]) "More business text."))
      (is (= "Net sales rose." (get-in result ["7" :text]))))))

(deftest extract-items-text-10q-parts-test
  (let [f #'edgar.extract/extract-items-text
        text (str "PART I. FINANCIAL INFORMATION\n\n"
                  "ITEM 1. FINANCIAL STATEMENTS\nBalance sheet.\n\n"
                  "ITEM 2. MANAGEMENT'S DISCUSSION AND ANALYSIS\nSales grew.\n\n"
                  "PART II. OTHER INFORMATION\n\n"
                  "ITEM 1. LEGAL PROCEEDINGS\nLawsuits.\n\n"
                  "ITEM 6. EXHIBITS AND REPORTS ON FORM 8-K\nExhibit list.")
        result (f text (set (keys extract/items-10q)) {:parts? true})]
    (is (= #{"I-1" "I-2" "II-1" "II-6"} (set (keys result))))
    (is (str/starts-with? (get-in result ["I-1" :text]) "Balance sheet."))
    (is (str/starts-with? (get-in result ["I-2" :text]) "Sales grew."))
    (is (= "Lawsuits." (get-in result ["II-1" :text])))))

(deftest sgml-table-tags-stay-on-plain-text-path-test
  ;; Pre-2001 .txt filings mark tables with SGML <TABLE> tags; they must not
  ;; be routed to the HTML path (edgar.tables/html-content? is shared).
  (let [text "ITEM 1. BUSINESS\nWidgets.\n<TABLE>\n<CAPTION>\nSales  100\n</TABLE>\n\nITEM 2. PROPERTIES\nPlants.\n"
        result (with-redefs [edgar.filing/filing-html (fn [_] text)]
                 (extract/extract-items {:form "10-K405"}))]
    (is (= #{"1" "2"} (set (keys result))))
    (is (every? #(= :plain-text-regex (:method %)) (vals result)))
    (is (= "Plants." (get-in result ["2" :text])))))

(def ^:private plain-text-filing-content
  "ANNUAL REPORT ON FORM 10-K

ITEM 1. BUSINESS
Acme Corp manufactures widgets for industrial use.
Revenue was $100 million last year.

ITEM 1A. RISK FACTORS
Competition is intense in the widget market.
Raw material costs present a risk.

ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS
Revenue increased 10% driven by volume growth.
Operating income improved year over year.")

(deftest extract-items-plain-text-routing-test
  (testing "plain-text filing routes to extract-items-text, not HTML path"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] plain-text-filing-content)]
                   (extract/extract-items {:form "10-K"} :items #{"1" "1A" "7"}))]
      (testing "all three items extracted"
        (is (= #{"1" "1A" "7"} (set (keys result)))))
      (testing "method is :plain-text-regex, not :html-heading-boundaries"
        (is (every? #(= :plain-text-regex (:method %)) (vals result))))
      (testing "item 1 contains business text"
        (is (str/includes? (get-in result ["1" :text]) "widgets")))
      (testing "item 1A contains risk text"
        (is (str/includes? (str/lower-case (get-in result ["1A" :text])) "risk")))
      (testing "item 7 contains MD&A text"
        (is (str/includes? (get-in result ["7" :text]) "Revenue")))
      (testing "heading lines are excluded from :text (Issue #12 regression)"
        (is (not (re-find #"(?i)ITEM\s+1\b" (get-in result ["1" :text])))
            "item 1 body must not contain its own heading")
        (is (not (re-find #"(?i)ITEM\s+1A\b" (get-in result ["1A" :text])))
            "item 1A body must not contain its own heading"))))
  (testing "a filing without a primary document has no items"
    (doseq [html [nil "   "]]
      (is (= {} (with-redefs [edgar.filing/filing-html (fn [_] html)]
                  (extract/extract-items {:form "10-K"} :items #{"1"}))))))
  (testing "HTML content is NOT routed to plain-text path"
    (let [result (with-redefs [edgar.filing/filing-html (fn [_] mock-filing-html)]
                   (extract/extract-items {:form "10-K"} :items #{"1A"}))]
      (is (= :html-heading-boundaries (get-in result ["1A" :method]))))))

(deftest extract-items-plain-text-only-test
  ;; Regression: the plain-text path ignored :items and returned every item.
  (let [extract (fn [& opts]
                  (with-redefs [edgar.filing/filing-html (fn [_] plain-text-filing-content)]
                    (apply extract/extract-items {:form "10-K"} opts)))]
    (testing ":items restricts the result to the requested ids"
      (is (= #{"7"} (set (keys (extract :items #{"7"})))))
      (is (= #{"1A"} (set (keys (extract :items #{"1a"}))))))
    (testing "a requested item still ends at the next (unrequested) heading"
      (is (= "Competition is intense in the widget market.\nRaw material costs present a risk."
             (get-in (extract :items #{"1A"}) ["1A" :text]))))
    (testing "without :items all items are returned"
      (is (= #{"1" "1A" "7"} (set (keys (extract))))))
    (testing "extract-item works on plain text"
      (is (= "MANAGEMENT'S DISCUSSION AND ANALYSIS"
             (:title (with-redefs [edgar.filing/filing-html (fn [_] plain-text-filing-content)]
                       (extract/extract-item {:form "10-K"} "7"))))))))

(deftest batch-extract-result-keys-test
  (let [dir (str (fs/create-temp-dir))
        html "<html><body><p>Item 1. Business</p><p>Body.</p></body></html>"
        result (with-redefs [edgar.filing/filing-html (fn [_] html)]
                 (extract/batch-extract! [{:form "10-K" :accessionNumber "0000000000-25-000001"}]
                                         dir))]
    (try
      (testing "result maps carry :accession-number, as download-filings! does"
        (is (= [{:accession-number "0000000000-25-000001" :status :ok :items ["1"]}]
               (mapv #(update % :items vec) result))))
      (testing "the EDN file is named after the accession number"
        (is (= "Body." (get-in (edn/read-string (slurp (str dir "/0000000000-25-000001.edn")))
                               ["1" :text]))))
      (finally (fs/delete-tree dir)))))

;;; ---------------------------------------------------------------------------
;;; Headings without "Item" before the title, titles over two lines
;;; ---------------------------------------------------------------------------

(deftest titles-as-headings-test
  (let [toc (str "<table><tr><td>Item 1. Business</td><td>3</td></tr><tr><td>Item 1A. Risk Factors</td><td>9</td></tr>"
                 "<tr><td>Item 2. Properties</td><td>12</td></tr><tr><td>Item 3. Legal Proceedings</td><td>12</td></tr>"
                 "<tr><td>Item 7. Management's Discussion and Analysis</td><td>14</td></tr>"
                 "<tr><td>Item 8. Financial Statements and Supplementary Data</td><td>30</td></tr></table>")
        long-text (fn [s] (str/join (repeat 10 (str "<p>" s "</p>"))))
        body (str "<p>PART I</p><p>BUSINESS</p>" (long-text "We make widgets of many kinds and sell them.")
                  "<p><b>RISK FACTORS</b></p>" (long-text "It may rain on our widgets for a long time.")
                  "<p>PROPERTIES</p><p>One plant.</p>"
                  "<p>LEGAL PROCEEDINGS</p><p>None.</p>"
                  "<p>MANAGEMENT’S DISCUSSION AND ANALYSIS OF FINANCIAL</p><p>CONDITION AND RESULTS OF OPERATIONS</p>"
                  (long-text "Sales of widgets went up, and so did their cost.")
                  "<p>Legal Proceedings</p><p>See above.</p>"
                  "<p>FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA</p><p>REPORT OF THE AUDITORS</p>"
                  (long-text "The balance sheet of the widget maker is fine."))]
    (testing "First M&F 2008: the body has the titles alone, the contents write \"Item\""
      (let [items (items-of (html toc body))]
        (is (= ["1" "1A" "2" "3" "7" "8"] (sort-by #(#'extract/item-order %) (keys items))))
        (is (= "BUSINESS" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "We make widgets"))
        (is (= ["PROPERTIES" "One plant."] (items "2")))
        (is (= ["LEGAL PROCEEDINGS" "None."] (items "3")) "the one in place, not the one within Item 7")
        (testing "a title over two elements"
          (is (= "MANAGEMENT’S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS" (first (items "7"))))
          (is (str/starts-with? (second (items "7")) "Sales of widgets")))
        (is (str/starts-with? (second (items "8")) "REPORT OF THE AUDITORS"))))
    (testing "U.S. Home Systems 2008: the contents have no \"Item\" either"
      (let [toc (str "<p>BUSINESS 1</p><p>RISK FACTORS 9</p><p>PROPERTIES 12</p><p>LEGAL PROCEEDINGS 12</p>"
                     "<p>MANAGEMENT’S DISCUSSION AND ANALYSIS 14</p><p>FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA 30</p>")
            items (items-of (html toc body))]
        (is (= 6 (count items)))
        (is (str/starts-with? (second (items "1A")) "It may rain"))))
    (testing "not when the filing has item headings"
      (let [items (items-of (html "<p>Item 1. Business</p>" (long-text "We make widgets.")
                                  "<p>RISK FACTORS</p>" (long-text "Rain.")
                                  "<p>Item 2. Properties</p><p>One plant.</p>"))]
        (is (= #{"1" "2"} (set (keys items))))))
    (testing "nor from a table of contents alone"
      (is (= {} (items-of (html "<p>BUSINESS</p><p>RISK FACTORS</p><p>PROPERTIES</p><p>LEGAL PROCEEDINGS</p>"
                                "<p>SELECTED FINANCIAL DATA</p><p>CONTROLS AND PROCEDURES</p>"
                                (long-text "We make widgets."))))))))

(deftest item-behind-the-title-test
  (testing "Fifth Third 2026: \"Risk Factors (Item 1A)\""
    (let [toc (str "<table><tr><td>Part I. Financial Information</td></tr>"
                   "<tr><td>Management’s Discussion and Analysis of Financial Condition and Results of Operations (Item 2)</td><td>3</td></tr>"
                   "<tr><td>Controls and Procedures (Item 4)</td><td>50</td></tr>"
                   "<tr><td>Financial Statements and Notes (Item 1)</td><td>51</td></tr>"
                   "<tr><td>Part II. Other Information</td></tr>"
                   "<tr><td>Legal Proceedings (Item 1)</td><td>121</td></tr><tr><td>Exhibits (Item 6)</td><td>122</td></tr></table>")
          items (items-of (html toc
                                "<p>PART I. FINANCIAL INFORMATION</p>"
                                "<div><a href=\"#toc\">Contents</a><p><b>Management’s Discussion and Analysis of Financial Condition and Results of Operations (Item 2)</b></p></div>"
                                "<p>Loans grew.</p>"
                                "<p>Controls and Procedures (Item 4)</p><p>Effective.</p>"
                                "<p>Financial Statements and Notes (Item 1)</p><p>Balance sheet.</p>"
                                "<p>PART II. OTHER INFORMATION</p>"
                                "<p>Legal Proceedings (Item 1)</p><p>See Note 16 (Item 1).</p>"
                                "<p>Exhibits (Item 6)</p><p>31.1 Certification</p>")
                          :form "10-Q")]
      (is (= {"I-2" ["Management’s Discussion and Analysis of Financial Condition and Results of Operations" "Loans grew."]
              "I-4" ["Controls and Procedures" "Effective."]
              "I-1" ["Financial Statements and Notes" "Balance sheet."]
              "II-1" ["Legal Proceedings" "See Note 16 (Item 1)."]
              "II-6" ["Exhibits" "31.1 Certification"]}
             items)))))

(deftest title-over-two-lines-test
  (testing "MAXXAM 2002: the last word of the title on a line of its own"
    (let [items (#'extract/extract-items-text
                 (str "ITEM 5.     MARKET FOR REGISTRANT'S COMMON EQUITY AND RELATED STOCKHOLDER\n"
                      "            MATTERS\n\n      The Company's common stock is listed.\n\n"
                      "ITEM 7.     MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS\n\n"
                      "            OF OPERATIONS\n\n      Sales went up.\n\n"
                      "ITEM 8.     FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA\n\n"
                      "            RESULTS OF OPERATIONS\n\n      See below.\n")
                 #{"5" "7" "8"} {:items-map extract/items-10k})]
      (is (= "MARKET FOR REGISTRANT'S COMMON EQUITY AND RELATED STOCKHOLDER MATTERS" (get-in items ["5" :title])))
      (is (= "The Company's common stock is listed." (get-in items ["5" :text])))
      (is (= "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS" (get-in items ["7" :title])))
      (is (= "Sales went up." (get-in items ["7" :text])))
      (testing "a subheading that is no part of the title stays in the text"
        (is (= "FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA" (get-in items ["8" :title])))
        (is (str/starts-with? (get-in items ["8" :text]) "RESULTS OF OPERATIONS")))))
  (testing "CIK 1040616, 1999: \"OF OPERATION\" on the second line, without the s"
    (let [items (#'extract/extract-items-text
                 (str "ITEM 7.  MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS\n"
                      "OF OPERATION.\n\n     See the discussion in the Annual Report.\n\n"
                      "ITEM 8.  FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA\n\nSee below.\n")
                 #{"7"} {:items-map extract/items-10k})]
      (is (str/starts-with? (get-in items ["7" :title]) "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATION"))
      (is (= "See the discussion in the Annual Report." (get-in items ["7" :text]))))))

(deftest items-of-form-8k-in-a-list-of-reports-test
  (testing "\"Item 7. Financial Statements and Exhibits\" of an 8-K does not end Item 14"
    (let [items (#'extract/extract-items-text
                 (str "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS\n\nSales went up.\n\n"
                      "ITEM 8. FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA\n\nSee the index.\n\n"
                      "ITEM 14. EXHIBITS, FINANCIAL STATEMENT SCHEDULES AND REPORTS ON FORM 8-K\n\n"
                      "(b) Reports on Form 8-K\n\nA report dated October 2, 1995:\n\n"
                      "Item 7. Financial Statements and Exhibits\n\n(c) Exhibits\n\n3.1 Bylaws\n")
                 #{"7" "8" "14"} {:items-map extract/items-10k})]
      (is (= "Sales went up." (get-in items ["7" :text])))
      (is (str/ends-with? (get-in items ["14" :text]) "3.1 Bylaws"))))
  (testing "nor does another item of an 8-K, which stays when the item has no other heading"
    (let [text (fn [& lines] (str/join "\n\n" lines))
          body ["ITEM 14. EXHIBITS AND REPORTS ON FORM 8-K" "(b) Reports on Form 8-K" "Item 5. Other Events" "(c) Exhibits"]
          extract #(#'extract/extract-items-text % #{"5" "14"} {:items-map extract/items-10k})
          with-item-5 (extract (apply text "ITEM 5. MARKET FOR REGISTRANT'S COMMON EQUITY" "Listed." body))
          without (extract (apply text body))]
      (is (= "Listed." (get-in with-item-5 ["5" :text])))
      (is (str/ends-with? (get-in with-item-5 ["14" :text]) "(c) Exhibits"))
      (is (= "(c) Exhibits" (get-in without ["5" :text]))))))

;;; ---------------------------------------------------------------------------
;;; 10-Q without a "PART I" heading in the body
;;; ---------------------------------------------------------------------------

(def ^:private no-part-one-10q-html
  ;; "PART I" stands in the table of contents only; the body goes from the
  ;; contents to the statements and names its first item "Item 2"
  "<html><body>
   <table>
    <tr><td>PART I - FINANCIAL INFORMATION</td></tr>
    <tr><td>Item 1.</td><td>Financial Statements</td><td>2</td></tr>
    <tr><td>Item 2.</td><td>Management's Discussion and Analysis of Financial Condition and Results of Operations</td><td>27</td></tr>
    <tr><td>Item 3.</td><td>Quantitative and Qualitative Disclosures About Market Risk</td><td>47</td></tr>
    <tr><td>Item 4.</td><td>Controls and Procedures</td><td>47</td></tr>
    <tr><td>PART II - OTHER INFORMATION</td></tr>
    <tr><td>Item 1.</td><td>Legal Proceedings</td><td>48</td></tr>
    <tr><td>Item 2.</td><td>Unregistered Sales of Equity Securities and Use of Proceeds</td><td>48</td></tr>
    <tr><td>Item 3.</td><td>Defaults Upon Senior Securities</td><td>48</td></tr>
    <tr><td>Item 4.</td><td>Mine Safety Disclosures</td><td>48</td></tr>
    <tr><td>Item 6.</td><td>Exhibits</td><td>49</td></tr>
   </table>
   <p>Condensed Consolidated Balance Sheets</p>
   <p>Total assets were 100.</p>
   <p>Item 2. Management's Discussion and Analysis of Financial Condition and Results of Operations</p>
   <p>Revenue rose in the quarter.</p>
   <p>Item 3. Quantitative and Qualitative Disclosures About Market Risk</p>
   <p>Rates did not change much.</p>
   <p>Item 4. Controls and Procedures</p>
   <p>The controls are effective.</p>
   <p>PART II - OTHER INFORMATION</p>
   <p>Item 1. Legal Proceedings</p>
   <p>No material proceedings.</p>
   <p>Item 2. Unregistered Sales of Equity Securities and Use of Proceeds</p>
   <p>No shares were sold.</p>
   <p>Item 3. Defaults Upon Senior Securities</p>
   <p>None.</p>
   <p>Item 4. Mine Safety Disclosures</p>
   <p>Not applicable.</p>
   <p>Item 6. Exhibits</p>
   <p>Exhibit 31.1</p>
  </body></html>")

(deftest part-by-title-10q-test
  (let [items (fn [html]
                (with-redefs [edgar.filing/filing-html (fn [_] html)]
                  (update-vals (extract/extract-items {:form "10-Q"}) :text)))]
    (testing "the items of Part I are found by their titles when the body has no PART I heading"
      (let [result (items no-part-one-10q-html)]
        (is (= "Revenue rose in the quarter." (result "I-2")))
        (is (= "Rates did not change much." (result "I-3")))
        (is (str/starts-with? (result "I-4") "The controls are effective."))
        (is (= "No shares were sold." (result "II-2")))
        (is (= "None." (result "II-3")))
        (is (= "Not applicable." (result "II-4")))
        (is (str/includes? (result "I-1") "Total assets were 100."))))
    (testing "and those of Part II when its heading is missing"
      (let [result (items (str/replace no-part-one-10q-html "<p>PART II - OTHER INFORMATION</p>" ""))]
        (is (= "Revenue rose in the quarter." (result "I-2")))
        (is (= "No material proceedings." (result "II-1")))
        (is (= "No shares were sold." (result "II-2")))
        (is (= "Exhibit 31.1" (result "II-6")))))
    (testing "a title of the filing's own leaves the item in the part of the last heading"
      (let [result (items (html "<p>PART II</p>"
                                "<p>Item 2. Share Repurchases</p><p>None in the quarter.</p>"
                                "<p>Item 6. Exhibits</p><p>Exhibit 31.1</p>"))]
        (is (= "None in the quarter." (result "II-2")))
        (is (nil? (result "I-2")))))
    (testing "plain text, also when the title is on the line below the number"
      (let [text (str "PART I - FINANCIAL INFORMATION\n"
                      "Item 1.  Financial Statements                         2\n"
                      "Item 2.  Management's Discussion and Analysis         9\n"
                      "PART II - OTHER INFORMATION\n"
                      "Item 2.  Changes in Securities                       15\n"
                      "Item 6.  Exhibits and Reports on Form 8-K            15\n\n"
                      "                  BALANCE SHEETS\n\nTotal assets were 100.\n\n"
                      "ITEM 2.\nMANAGEMENT'S DISCUSSION AND ANALYSIS\n\nRevenue rose in the quarter.\n\n"
                      "PART II - OTHER INFORMATION\n\n"
                      "Item 2.  Changes in Securities\n\nNone.\n\n"
                      "Item 6.  Exhibits and Reports on Form 8-K\n\nNo reports were filed.\n")
            result (items text)]
        (is (= "Revenue rose in the quarter." (result "I-2")))
        (is (= "None." (result "II-2")))
        (is (= "No reports were filed." (result "II-6")))))))

(deftest title-mda-10q-test
  ;; plain-text 10-Qs of the 1990s: "Item 2." only in the contents, and the
  ;; MD&A under its title alone
  (let [items (fn [text]
                (with-redefs [edgar.filing/filing-html (fn [_] text)]
                  (extract/extract-items {:form "10-Q"})))
        prose (str/join " " (repeat 60 "Revenue rose in the quarter and costs fell."))
        contents (str "PART I - FINANCIAL INFORMATION\n"
                      "Item 1.  Financial Statements                         2\n"
                      "Item 2.  Management's Discussion and Analysis         9\n"
                      "PART II - OTHER INFORMATION\n"
                      "Item 6.  Exhibits and Reports on Form 8-K            15\n\n"
                      "                  BALANCE SHEETS\n\nTotal assets were 100.\n\n")
        end (str "\n\nPART II - OTHER INFORMATION\n\n"
                 "Item 6.  Exhibits and Reports on Form 8-K\n\nNo reports were filed.\n")]
    (testing "the title alone is the heading, and its second line is no text"
      (let [result (items (str contents
                               "          MANAGEMENT'S DISCUSSION AND ANALYSIS OF\n"
                               "       FINANCIAL CONDITION AND RESULTS OF OPERATIONS\n\n"
                               prose end))]
        (is (= prose (:text (result "I-2"))))
        (is (= "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF OPERATIONS"
               (:title (result "I-2"))))
        (is (= "No reports were filed." (:text (result "II-6"))))))
    (testing "the section ends at a PART II heading without an item below it"
      (let [result (items (str contents "MANAGEMENT'S DISCUSSION AND ANALYSIS\n\n" prose
                               "\n\nPART II - OTHER INFORMATION\n\nThere are no legal proceedings.\n\n"
                               "Item 6.  Exhibits and Reports on Form 8-K\n\nNo reports were filed.\n"))]
        (is (= prose (:text (result "I-2"))))))
    (testing "a number alone before the title, and a blank line within it"
      (let [result (items (str contents
                               "2.   Management's Discussion and Analysis of Financial Condition and\n\n"
                               "     Results of Operations\n\n" prose end))]
        (is (= prose (:text (result "I-2"))))))
    (testing "a sentence that begins with the words is the first line of the text"
      (let [line "Management's discussion and analysis of earnings and related data"
            result (items (str contents line "\nare presented below. " prose end))]
        (is (= "" (:title (result "I-2"))))
        (is (str/starts-with? (:text (result "I-2")) line))))
    (testing "not when Item 2 has its text, nor for a short text under the title"
      (let [with-heading (str/replace contents "Total assets were 100.\n\n"
                                      (str "Total assets were 100.\n\nItem 2.  Management's Discussion and Analysis\n\n"
                                           prose prose "\n\n"))
            result (items (str with-heading "MANAGEMENT'S DISCUSSION AND ANALYSIS\n\n" prose end))]
        (is (str/starts-with? (:text (result "I-2")) prose))
        (is (str/includes? (:text (result "I-2")) "MANAGEMENT'S DISCUSSION AND ANALYSIS")))
      (let [result (items (str contents "MANAGEMENT'S DISCUSSION AND ANALYSIS\n\nSee the annual report." end))]
        (is (not (str/includes? (str (:text (result "I-2"))) "annual report")))))
    (testing "a 10-K is left alone"
      (with-redefs [edgar.filing/filing-html
                    (fn [_] (str "Item 1.  Business\n\nWe make things.\n\n"
                                 "MANAGEMENT'S DISCUSSION AND ANALYSIS\n\n" prose
                                 "\n\nItem 2.  Properties\n\nOne plant.\n"))]
        (is (str/includes? (:text ((extract/extract-items {:form "10-K"}) "1")) prose))))))

(deftest contents-links-test
  ;; Honeywell 2026, Morgan Stanley 2026: sections under titles of the filing's
  ;; own, in its own order; the items are named in a table of contents whose
  ;; entries link to the sections, and in an index at the end
  (let [toc (str "<table>"
                 "<tr><td><a href=\"#s1\">1</a></td><td><a href=\"#s1\">About the Company</a></td></tr>"
                 "<tr><td><a href=\"#s2\">30</a></td><td><a href=\"#s2\">Risk Factors</a></td></tr>"
                 "<tr><td><a href=\"#s3\">40</a></td><td><a href=\"#s3\">Unresolved Staff Comments</a></td></tr>"
                 "<tr><td><a href=\"#s4\">40</a></td><td><a href=\"#s4\">Properties</a></td></tr>"
                 "<tr><td><a href=\"#s5\">41</a></td><td><a href=\"#s5\">Legal Proceedings</a></td></tr>"
                 "<tr><td><a href=\"#s6\">90</a></td><td><a href=\"#s6\">Signatures</a></td></tr>"
                 "</table>")
        index (str "<table><tr><td>Item 1A.</td><td>Risk Factors</td><td>30</td></tr>"
                   "<tr><td>Item 1B.</td><td>Unresolved Staff Comments</td><td>40</td></tr>"
                   "<tr><td>Item 2.</td><td>Properties</td><td>40</td></tr>"
                   "<tr><td>Item 3.</td><td>Legal Proceedings</td><td>41</td></tr></table>")
        body (str "<div id=\"s1\"><p>ABOUT THE COMPANY</p><p>We make widgets.</p></div>"
                  "<div id=\"s2\"><p><a href=\"#toc\">TABLE OF CONTENTS</a></p><p>RISK FACTORS</p>"
                  "<p>It may rain. See the section titled <a href=\"#s5\">Legal Proceedings</a>.</p></div>"
                  "<div id=\"s3\"><p>UNRESOLVED STAFF COMMENTS</p><p>None.</p></div>"
                  "<div id=\"s4\"><p>PROPERTIES</p><p>One plant in Ohio.</p></div>"
                  "<div id=\"s5\"><p>LEGAL PROCEEDINGS</p><p>We are party to two lawsuits.</p></div>"
                  "<div id=\"s6\"><p>SIGNATURES</p><p>/s/ Chief Executive Officer</p></div>")
        doc (html toc body index)]
    (testing "an item begins where its entry of the contents links to, up to the next item"
      (is (= {"1A" ["Risk Factors" "It may rain. See the section titled Legal Proceedings."]
              "1B" ["Unresolved Staff Comments" "None."]
              "2" ["Properties" "One plant in Ohio."]
              "3" ["Legal Proceedings" "We are party to two lawsuits."]}
             (items-of doc))))
    (testing "such an item says how it was found"
      (with-redefs [edgar.filing/filing-html (fn [_] doc)]
        (is (= :contents-links (:method ((extract/extract-items {:form "10-K"}) "1A"))))))
    (testing "two links are no table of contents"
      (is (= ["30" "40"]
             (map second (vals (items-of (html (str "<table>"
                                                    "<tr><td><a href=\"#s2\">Risk Factors</a></td></tr>"
                                                    "<tr><td><a href=\"#s4\">Properties</a></td></tr></table>")
                                               (str/replace body "<a href=\"#s5\">Legal Proceedings</a>" "Legal Proceedings")
                                               (str "<table><tr><td>Item 1A.</td><td>Risk Factors</td><td>30</td></tr>"
                                                    "<tr><td>Item 2.</td><td>Properties</td><td>40</td></tr></table>"))))))))
    (testing "not in a 10-Q, whose items have other titles"
      (is (not-any? #(= "None." (second %)) (vals (items-of doc :form "10-Q")))))))

(deftest contents-links-leave-headings-alone-test
  (let [toc (str "<table>"
                 "<tr><td><a href=\"#i1\">Item 1.</a></td><td><a href=\"#i1\">Business</a></td></tr>"
                 "<tr><td><a href=\"#wrong\">Item 1B.</a></td><td><a href=\"#i1b\">Unresolved Staff Comments</a></td></tr>"
                 "<tr><td><a href=\"#i2\">Item 2.</a></td><td><a href=\"#i2\">Properties</a></td></tr>"
                 "<tr><td><a href=\"#i3\">Item 3.</a></td><td><a href=\"#i3\">Legal Proceedings</a></td></tr>"
                 "</table>")
        doc (html toc
                  "<p id=\"i1\">Item 1. Business</p><p>We make widgets.</p>"
                  "<p><span id=\"i1b\">Item 1B. Unresolved Staff Comments</span></p><p>None.</p>"
                  "<p id=\"i2\">Item 2. Properties</p><p>One plant.</p>"
                  "<p id=\"i3\">Item 3. Legal Proceedings</p><p>None.</p>"
                  "<p id=\"wrong\">Note 7. Other</p><p>" (str/join " " (repeat 80 "Figures and more figures.")) "</p>")]
    (testing "a short item under its own heading stays as it is, whatever the links say"
      (is (= {"1" ["Business" "We make widgets."]
              "1B" ["Unresolved Staff Comments" "None."]
              "2" ["Properties" "One plant."]}
             (select-keys (items-of doc) ["1" "1B" "2"]))))))

;;; From a consumer's rerun on 0.5.13

(deftest entry-of-a-list-test
  (let [pad (str/join (repeat 700 " "))
        row (fn [& cells] (str "<tr>" (str/join (map #(str "<td>" pad % "</td>") cells)) "</tr>"))
        body (str "<p>Item 1. Description of Business</p><p>We sell travel.</p>"
                  "<p>Item 2. Description of Property</p><p>One office.</p>"
                  "<p>Item 3. Legal Proceedings</p><p>None.</p>")]
    (testing "Kinder Travel 2009: a table of contents is a list of items whatever white space its source has"
      (let [toc (str "<table>" (row "Item 1. Description of Business" "5") (row "Item 1A. Risk Factors" "")
                     (row "Item 2. Description of Property" "15") (row "Item 3. Legal Proceedings" "15") "</table>")
            items (items-of (html toc body))]
        (is (= #{"1" "2" "3"} (set (keys items))) "an entry with nothing behind its title is no item")
        (is (= "We sell travel." (second (items "1"))))))
    (testing "an entry is no more than that entry"
      (let [toc (str "<table>" (row "Item 1. Description of Business" "5") (row "Item 1B. Unresolved Staff Comments" "N/A")
                     (row "Item 2. Description of Property" "15") (row "Item 3. Legal Proceedings" "15") "</table>")]
        (is (= "N/A" (second ((items-of (html toc body)) "1B"))))
        (is (not (contains? (items-of (html toc body) :remove-tables? true) "1B")))))
    (testing "Entergy 2003: a table of contents with several entries for an item, in an order of its own"
      (let [entry (fn [title item page]
                    (str "<tr><td>" title "</td><td>" item "</td><td>" page "</td></tr>"
                         (str/join (for [i (range 4)] (str "<tr><td>A section of the report, number " i "</td><td></td><td>" page "</td></tr>")))))
            toc (str "<table>"
                     (entry "Entergy's Business" "Part I. Item 1." 1)
                     (entry "Management's Financial Discussion and Analysis" "Part II. Item 7." 5)
                     (entry "Consolidated Financial Statements" "Part II. Item 8." 43)
                     (entry "Utility" "Part I. Item 1." 104)
                     (entry "Management's Financial Discussion and Analysis" "Part II. Item 7." 147)
                     (entry "Financial Statements" "Part II. Item 8." 163)
                     (entry "Non-Utility Nuclear" "Part I. Item 1." 127)
                     "</table>")
            report (str/join (repeat 60 "<p>The results of the year were good, and the notes say why.</p>"))
            items (items-of (html toc "<p>PART I</p>" report "<p>Item 2. Properties</p><p>Plants.</p>"))]
        (is (= "Plants." (second (items "2"))))
        (is (not (str/includes? (str (second (items "1"))) "results of the year"))
            "Item 1 is not all that stands between PART I and Item 2")))))

(deftest lettered-number-of-another-item-test
  (let [doc (fn [heading]
              (html "<p>Item 1. Business</p><p>Widgets.</p>"
                    heading "<p>Text of this section.</p>"
                    "<p>Item 2. Properties</p><p>One plant.</p>"
                    "<p>Item 7. Management's Discussion and Analysis of Financial Condition</p><p>A good year.</p>"
                    "<p>Item 10. Directors and Executive Officers of the Registrant</p><p>See the proxy statement.</p>"))]
    (testing "Antigenics 2003: Item 1A with the title of Item 10 is no Item 1A, and ends Item 1"
      (let [items (items-of (doc "<p>Item 1A. Directors and Executive Officers of the Registrant</p>"))]
        (is (not (contains? items "1A")))
        (is (= ["Business" "Widgets."] (items "1")))
        (is (= "See the proxy statement." (second (items "10"))))))
    (testing "a title with a word of the item's own stays"
      (is (= "Text of this section."
             (second ((items-of (doc "<p>Item 7A. Management's Discussion of Market Risk</p>")) "7A")))))))

(deftest title-in-the-source-test
  (testing "Boatatopia 2008: a line break of the source within the title"
    (is (= ["PLAN OF OPERATION" "We plan."]
           ((items-of (html "<p>ITEM 1. BUSINESS</p><p>Boats.</p>"
                            "<p>ITEM\n7.&#160;&#160;&#160;&#160;PLAN\nOF OPERATION</p><p>We plan.</p>"
                            "<p>ITEM 8. FINANCIAL STATEMENTS</p><p>See below.</p>"))
            "7"))))
  (testing "Business Marketing Services 2009: a first word split after its first letter"
    (is (= ["Risk Factors" "It may rain."]
           ((items-of (html "<p>ITEM 1 Business</p><p>Marketing.</p>"
                            "<p><a name=\"1a\">ITEM 1A</a>&#160;&#160;&#160;R<!--EFPlaceholder-->\n isk\nFactors</p><p>It may rain.</p>"
                            "<p>ITEM 2 Properties</p><p>One office.</p>"))
            "1A"))))
  (testing "\"Item 9.A CONTROLS\" is Item 9A"
    (is (= {"9" ["CHANGES IN AND DISAGREEMENTS WITH ACCOUNTANTS" "None."]
            "9A" ["CONTROLS AND PROCEDURES" "They work."]
            "9B" ["OTHER INFORMATION" "None"]}
           (select-keys (items-of (html "<p>Item 9. CHANGES IN AND DISAGREEMENTS WITH ACCOUNTANTS</p><p>None.</p>"
                                        "<p>Item 9.A CONTROLS AND PROCEDURES</p><p>They work.</p>"
                                        "<p>Item 9.B OTHER INFORMATION</p><p>None</p>"
                                        "<p>Item 10. Directors and Executive Officers</p><p>See proxy.</p>"))
                        ["9" "9A" "9B"])))))

(deftest plain-text-item-one-test
  (let [f (fn [text] (update-vals (#'extract/extract-items-text text (set (keys extract/items-10k)) {:items-map extract/items-10k})
                                  (juxt :title :text)))
        business (str/join "\n" (repeat 40 "We make widgets of many kinds and sell them everywhere."))
        rest-of "\n\nITEM 2. PROPERTIES\n\nOne plant.\n\nITEM 3. LEGAL PROCEEDINGS\n\nNone.\n"]
    (testing "Safeco 1998: PART I on the line of the heading"
      (let [items (f (str "PART I  ITEM 1. BUSINESS\n\nGENERAL\n\n" business rest-of))]
        (is (= "BUSINESS" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "GENERAL\n\nWe make widgets"))))
    (testing "not in a list of the documents incorporated by reference, nor before a sentence"
      (let [items (f (str "Part IV, Item 14\n\nITEM 1. BUSINESS\n\n" business rest-of
                          "\nPART I, Item 3. There are no legal proceedings pending.\n"
                          "\nPart II, Item 7, \"Management's Discussion and Analysis\" says more.\n"))]
        (is (= #{"1" "2" "3"} (set (keys items))))
        (is (str/starts-with? (second (items "3")) "None."))))
    (testing "Widecom 1998: PART I and BUSINESS, no item number"
      (let [items (f (str "                PART I\n\nBUSINESS\n\nTHE COMPANY\n\n" business rest-of))]
        (is (= "BUSINESS" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "THE COMPANY\n\nWe make widgets"))
        (is (str/ends-with? (second (items "1")) "everywhere."))))
    (testing "CIK 350737, 2004: \"1. Business\" below PART I, without the word Item"
      (let [items (f (str "                Part I\n\n1. Business\n\n     General:  " business rest-of))]
        (is (= "Business" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "General:  We make widgets")))
      (testing "but a sentence that begins with the word is text"
        (let [items (f (str "PART I\n\nBusiness was good in all regions.\n\n" business rest-of))]
          (is (= "" (first (items "1"))))
          (is (str/starts-with? (second (items "1")) "Business was good")))))
    (testing "PART I alone: the title is blank; MasTec 1998: BUSINESS alone"
      (is (= "" (first ((f (str "PART I\n\n" business rest-of)) "1"))))
      (is (= "BUSINESS" (first ((f (str "Cover page.\n\n            BUSINESS\n\nGeneral\n\n" business rest-of)) "1")))))
    (testing "not when Item 1 has a heading with text, or when little text follows"
      (is (= ["BUSINESS" "Widgets."] ((f (str "PART I\n\n" business "\n\nITEM 1. BUSINESS\n\nWidgets." rest-of)) "1")))
      (is (not (contains? (f (str "PART I\n\nNote." rest-of)) "1"))))
    (testing "Quipp 2003: \"ITEM I -- BUSINESS\""
      (is (= "BUSINESS" (first ((f (str "ITEM I -- BUSINESS\n\n" business rest-of)) "1")))))))

(deftest plain-text-strays-and-lists-test
  (let [f (fn [text] (update-vals (#'extract/extract-items-text text (set (keys extract/items-10k)) {:items-map extract/items-10k})
                                  (juxt :title :text)))
        prose (fn [word] (str/join "\n" (repeat 12 (str "The " word " of the company are described in these lines of text."))))]
    (testing "JWGenesis 1998: the matters put to a vote are numbered as items, and none of them is one"
      (let [items (f (str "ITEM 1. BUSINESS\n\n" (prose "products")
                          "\n\nITEM 2. PROPERTIES\n\n" (prose "plants")
                          "\n\nITEM 3. LEGAL PROCEEDINGS\n\n" (prose "lawsuits")
                          "\n\nITEM 4. SUBMISSION OF MATTERS TO A VOTE OF SECURITY HOLDERS\n\nThe votes were:\n"
                          "\nItem 1. Election of Directors:\n\nAll were elected.\n"
                          "\nItem 2. Approval and Adoption of the Stock Option Plan\n\nApproved.\n"
                          "\nItem 3. Approval and Adoption of the Bonus Plan\n\nApproved.\n"
                          "\nITEM 5. MARKET FOR THE REGISTRANT'S COMMON EQUITY\n\n" (prose "shares") "\n"))]
        (is (= "BUSINESS" (first (items "1"))))
        (is (str/starts-with? (second (items "1")) "The products"))
        (is (str/starts-with? (second (items "2")) "The plants"))
        (is (str/starts-with? (second (items "3")) "The lawsuits"))))
    (testing "Aon 2001: an index of the items at the end does not stand for the sections"
      (let [titles ["BUSINESS" "PROPERTIES" "LEGAL PROCEEDINGS" "SUBMISSION OF MATTERS TO A VOTE OF SECURITY HOLDERS"
                    "MARKET FOR THE REGISTRANT'S COMMON STOCK" "SELECTED FINANCIAL DATA"
                    "MANAGEMENT'S DISCUSSION AND ANALYSIS" "FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA"
                    "CHANGES IN AND DISAGREEMENTS WITH ACCOUNTANTS" "DIRECTORS AND EXECUTIVE OFFICERS OF THE REGISTRANT"]
            body (str/join (map-indexed (fn [i t] (str "ITEM " (inc i) ". " t "\n\n" (prose "matters") "\n\n")) titles))
            index (str/join (map-indexed (fn [i t] (str "Item " (inc i) ". " (str/capitalize t) "    Annual Report, page " (+ 10 i) "\n")) titles))
            items (f (str body "CROSS REFERENCE SHEET\n\n" index "\nSIGNATURES\n\n" (prose "signatures")))]
        (is (str/starts-with? (second (items "1")) "The matters"))
        (is (str/starts-with? (second (items "7")) "The matters"))))
    (testing "\"ITEM 7.A QUANTITATIVE\" is Item 7A"
      (is (= "QUANTITATIVE AND QUALITATIVE DISCLOSURES ABOUT MARKET RISK"
             (first ((f (str "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS\n\nA good year.\n\n"
                             "ITEM 7.A QUANTITATIVE AND QUALITATIVE DISCLOSURES ABOUT MARKET RISK\n\nRates.\n\n"
                             "ITEM 8. FINANCIAL STATEMENTS AND SUPPLEMENTARY DATA\n\nSee below.\n"))
                     "7A")))))))

;;; ---------------------------------------------------------------------------
;;; Running page headers (edgar.text/running-headers, plain-headers)
;;; ---------------------------------------------------------------------------

(deftest items-without-page-headers-test
  (let [items (fn [doc] (with-redefs [edgar.filing/filing-html (fn [_] doc)]
                          (extract/extract-items {:form "10-K"} :items #{"1"})))]
    (testing "HTML: the header and the link at the page breaks go, the page numbers stay"
      (let [page (fn [n] (str "<p>Segment " n " makes widgets in three plants and sells them in many countries.</p>"
                              "<p>" n "</p><p><a href=\"#toc\">Table of Contents</a></p><p>Widgets, Inc.</p>"))
            text (get-in (items (str "<html><body><p>Item 1. Business</p>" (str/join (map page (range 1 6)))
                                     "<p>Item 2. Properties</p><p>One plant.</p></body></html>"))
                         ["1" :text])]
        (is (= (str/join "\n\n" (for [n (range 1 6)]
                                  (str "Segment " n " makes widgets in three plants and sells them in many countries.\n\n" n)))
               text))))
    (testing "plain text: the header lines at the <PAGE> lines go"
      (let [page (fn [n] (str "Segment " n " makes widgets in three plants.\n\n      - " n " -\n<PAGE>\n"
                              "            WIDGETS, INC.\n\n"))
            text (get-in (items (str "ITEM 1. BUSINESS\n\n" (str/join (map page (range 1 6)))
                                     "The end of it.\n\nITEM 2. PROPERTIES\n\nOne plant.\n"))
                         ["1" :text])]
        (is (= (str (str/join "\n\n" (for [n (range 1 6)] (str "Segment " n " makes widgets in three plants.")))
                    "\n\nThe end of it.")
               text))))))
