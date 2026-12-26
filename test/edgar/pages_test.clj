(ns edgar.pages-test
  "The wording of the index entries and page footers is that of real filings."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.extract :as extract]
            [edgar.filing]
            [edgar.pages :as pages]))

;;; ---------------------------------------------------------------------------
;;; Page references
;;; ---------------------------------------------------------------------------

(defn- pages-of [text]
  (some-> (pages/references text false) :ranges pages/merge-ranges pages/format-ranges))

(deftest references-test
  (testing "pages alone (Student Loan Corp, Fifth Third)"
    (is (= "2-26" (pages-of "2-26")))
    (is (= "2, 21-26" (pages-of "2, 21-26")))
    (is (= "19-20, 89-92" (pages-of "19-20, 89-92\nEmployees 30\nSegment Information 31-34, 86-87"))
        "the lines after the item's own pages are about parts of it"))
  (testing "pages in words"
    (is (= "56-65" (pages-of "See “Business” at pages 56 through 65.")))
    (is (= "28-31" (pages-of "See \"Interest Rate Risk Management\" at Page 28 through Page 31.")))
    (is (= "61-62" (pages-of "Note 19 “Commitments and Contingencies” on pages 61 and 62.")))
    (is (= "F-3-F-8" (pages-of "The information required by this Item is set forth on pages F-3 through F-8."))))
  (testing "quoted headings are captions"
    (is (= ["Risk Factors"] (:captions (pages/references "See “Risk Factors” at pages 21 through 24." false)))))
  (testing "parts with their pages (Intel)"
    (is (= "18-32, 34-36, 65-72"
           (pages-of (str "Liquidity and capital resources Pages 29-32\nResults of operations Pages 18-29\n"
                          "Critical accounting estimates Pages 34-36, 65-72")))))
  (testing "years and other numbers are no pages"
    (is (= "40-41" (pages-of "Consolidated Balance Sheets at December 31, 2007 and 2006 40\nStatements of Income 41"))))
  (testing "management's annual report on internal control is in this document (First Citizens)"
    (is (= "38" (pages-of "Management’s Annual Report on Internal Control over Financial Reporting 38"))))
  (testing "the entry ends at the next part or item"
    (is (= "25" (pages-of "25\nPART II. OTHER INFORMATION 26\nItem 1. Legal Proceedings 26"))))
  (testing "what the item should be read with is not part of it (JPMorgan)"
    (is (= "17-117" (pages-of (str "Management’s discussion and analysis appears on pages 17 through 117. Such information should be "
                                   "read in conjunction with the consolidated financial statements, which appear on pages 118 through 211."))))
    (is (nil? (pages-of "For further information see Note 10 on pages 155–158."))))
  (testing "a section that also refers to a page (JPMorgan, item 5)"
    (is (nil? (pages-of (str "For the high and low sales prices, see page 218.\n"
                             (str/join "\n" (repeat 10 "The Board of Directors authorized the repurchase of common stock.")))))))
  (testing "no references"
    (doseq [text ["" "None" "*" "None\nExecutive Officers of the Bancorp 92-93"
                  ;; the number of something else (JPMorgan)
                  "Refer to Item 10."
                  "See Note 12"
                  ;; another document
                  "Incorporated by reference to the Company's Annual Report on Page 42."
                  "See pages 34 through 44 of the 2007 Annual Report to Shareholders."
                  ;; a section, with the printed page number after it
                  "The Company did not submit any matters to a vote of the security holders during 2008.\n\n2"
                  (str "See page 12. " (str/join (repeat 5000 "x")))]]
      (is (nil? (pages-of text)) text))))

(deftest merge-ranges-test
  (let [p (fn [n] ["" n])]
    (is (= [[(p 2) (p 9)] [(p 12) (p 12)]]
           (pages/merge-ranges [[(p 12) (p 12)] [(p 5) (p 9)] [(p 2) (p 4)] [(p 3) (p 3)]])))
    (is (= [] (pages/merge-ranges [[(p 9) (p 3)]])) "backwards")
    (is (= "2-9, F-1" (pages/format-ranges [[(p 2) (p 9)] [["F-" 1] ["F-" 1]]])))))

;;; ---------------------------------------------------------------------------
;;; Filings with an index
;;; ---------------------------------------------------------------------------

(defn- filing
  "A filing of ten pages whose items have no headings of their own, with a
   footer made from the page number and an index of [item title entry]."
  [footer entries]
  (let [body {2 "<p>Management’s Discussion and Analysis</p><p>We sell widgets.</p>"
              4 "<p>Sales rose on page four.</p><table><tr><td>Sales</td><td>1,234</td></tr></table>"
              5 "<p>Costs fell.</p><p>RISK FACTORS</p><p>Demand may fall.</p>"
              6 "<p>Widgets may break.</p><p>Properties</p><p>We own a plant.</p><p>Legal Proceedings</p><p>We were sued.</p>"
              8 "<p>Consolidated Statements of Income</p><p>Net income was 5.</p>"}]
    (str "<html><body><p>Annual report</p>"
         (str/join (for [n (range 1 11)]
                     (str (when (< 1 n) "<p><a href=\"#toc\">Table of Contents</a></p>")
                          (body n (str "<p>This is the text of page " (nth ["" "one" "two" "three" "four" "five" "six" "seven" "eight" "nine" "ten"] n) ".</p>"))
                          "<p>" (footer n) "</p><hr style=\"page-break-after:always\">")))
         "<table>"
         (str/join (for [[item title entry] entries]
                     (str "<tr><td>Item " item ".</td><td>" title "</td><td>" entry "</td></tr>")))
         "</table></body></html>")))

(def ^:private entries
  [["1A" "Risk Factors" "5-6"]
   ["1B" "Unresolved Staff Comments" "None"]
   ["2" "Properties" "6"]
   ["3" "Legal Proceedings" "6"]
   ["7" "Management’s Discussion and Analysis of Financial Condition and Results of Operations" "2-5"]
   ["8" "Financial Statements and Supplementary Data" "8-9"]
   ["11" "Executive Compensation" "*"]])

(defn- items [html & opts]
  (with-redefs [edgar.filing/filing-html (fn [_] html)]
    (apply extract/extract-items {:form "10-K"} opts)))

(deftest cross-reference-index-test
  (doseq [footer [str #(str "- " % " -") #(str "Page " %)
                  #(if (even? %) (str % " Fifth Third Bancorp") (str "Fifth Third Bancorp " %))
                  #(str "Apple Inc. | 2026 Form 10-K | " %)
                  #(if (even? %) (str % " 2025 FORM 10-K") (str "2025 FORM 10-K " %))]]
    (testing (footer 7)
      (let [r (items (filing footer entries))
            text #(str/replace (get-in r [% :text]) #"\n+" " / ")]
        (testing "the text of the pages, from the heading of the item to that of the next"
          (is (str/starts-with? (text "1A") "RISK FACTORS / Demand may fall. / "))
          (is (str/ends-with? (text "1A") "Widgets may break."))
          (is (= "Properties / We own a plant." (text "2")))
          (is (= "Legal Proceedings / We were sued." (text "3")))
          (is (str/starts-with? (text "7") "Management’s Discussion and Analysis / We sell widgets."))
          (is (str/ends-with? (text "7") "Costs fell."))
          (is (str/starts-with? (text "8") "Consolidated Statements of Income / Net income was 5."))
          (is (str/ends-with? (text "8") "This is the text of page nine.")))
        (testing "says where the text is from"
          (is (= {:method :cross-reference-index :pages "2-5" :index-entry "2-5"
                  :title "Management’s Discussion and Analysis of Financial Condition and Results of Operations"}
                 (dissoc (r "7") :text))))
        (testing "other entries stay as they are"
          (is (= {:title "Unresolved Staff Comments" :text "None" :method :html-heading-boundaries} (r "1B")))
          (is (= "*" (get-in r ["11" :text]))))))))

(deftest cross-reference-index-options-test
  (let [html (filing str entries)]
    (testing ":items gives the same section"
      (is (= (select-keys (items html) ["7"]) (items html :items #{"7"}))))
    (testing ":remove-tables? drops the tables of the pages, not the sections"
      (let [with (get-in (items html) ["7" :text])
            without (get-in (items html :remove-tables? true) ["7" :text])]
        (is (str/includes? with "1,234"))
        (is (not (str/includes? without "1,234")))
        (is (str/includes? without "Sales rose on page four."))))))

(deftest page-numbers-at-the-top-test
  (let [html (str "<html><body>"
                  (str/join (for [n (range 1 11)]
                              (str "<hr><p>" n "</p>"
                                   ({3 "<p>Management’s Discussion and Analysis</p>" 6 "<p>Risk Factors</p>"} n)
                                   "<p>Text " (char (+ 96 n)) ".</p>")))
                  "<table><tr><td>Item 1A. Risk Factors</td><td>6</td></tr>"
                  "<tr><td>Item 2. Properties</td><td>None</td></tr>"
                  "<tr><td>Item 7. Management’s Discussion and Analysis</td><td>3-4</td></tr></table></body></html>")
        r (items html)]
    (is (= "Management’s Discussion and Analysis\n\nText c.\n\n4\n\nText d." (get-in r ["7" :text])))
    (is (= "Risk Factors\n\nText f." (get-in r ["1A" :text])))))

(deftest run-in-heading-test
  (testing "a heading in capitals that begins a paragraph (GE)"
    (let [html (str/replace (filing str entries) "<p>RISK FACTORS</p><p>Demand"
                            "<p>RISK FACTORS. The following may happen. Demand")]
      (is (str/starts-with? (get-in (items html) ["1A" :text]) "RISK FACTORS. The following may happen."))
      (is (str/ends-with? (get-in (items html) ["7" :text]) "Costs fell.")))))

(deftest unnamed-index-test
  (testing "an index that does not write \"Item\", with an entry in two lines (Citigroup)"
    (let [row #(str "<tr><td>" %1 "</td><td>" %2 "</td></tr>")
          html (str/replace (filing str []) "<table></table>"
                            (str "<p>FORM 10-K CROSS-REFERENCE INDEX</p><table>" (row "Item Number" "Page") (row "Part I" "")
                                 (row "1A. Risk Factors" "5–6") (row "1B. Unresolved Staff Comments" "Not Applicable")
                                 (row "2. Properties" "6*") (row "Part II" "")
                                 (row "7. Management’s Discussion and Analysis of Financial Condition and Results of Operations" "2–3,")
                                 (row "" "5") (row "8. Other Matters" "8–9") "</table>"))
          r (items html)]
      (is (= {"1A" "5-6" "2" "6" "7" "2-3, 5"} (update-vals r :pages))
          "8 has the title of another item")
      (is (= "Management’s Discussion and Analysis of Financial Condition and Results of Operations" (get-in r ["7" :title])))
      (is (= "Properties\n\nWe own a plant.\n\nLegal Proceedings\n\nWe were sued." (get-in r ["2" :text]))))))

(deftest unreliable-index-test
  (testing "pages of another document: the items are not on them"
    (let [r (items (filing str [["1A" "Risk Factors" "9-10"] ["2" "Properties" "3"] ["7" "Management’s Discussion and Analysis" "7-9"]]))]
      (is (= "7-9" (get-in r ["7" :text])))
      (is (= #{:html-heading-boundaries} (set (map :method (vals r)))))))
  (testing "only first pages: where the items end is not known"
    (let [r (items (filing str [["1A" "Risk Factors" "5"] ["2" "Properties" "6"] ["7" "Management’s Discussion and Analysis" "2"]]))]
      (is (= "2" (get-in r ["7" :text])))))
  (testing "a 10-KSB, whose MD&A is item 6 and not 7"
    (let [html (filing str [["2" "Description of Property" "6"] ["6" "Management’s Discussion and Analysis" "2-5"]
                            ["7" "Financial Statements" "8"]])]
      (with-redefs [edgar.filing/filing-html (constantly html)]
        (is (= ["2-5" "8"] (map #(:pages (get (extract/extract-items {:form "10-KSB"}) %)) ["6" "7"]))))))
  (testing "pages that the filing does not have"
    (let [r (items (filing str (conj entries ["15" "Exhibits" "40-42"])))]
      (is (= "40-42" (get-in r ["15" :text])))
      (is (= "2-5" (get-in r ["7" :pages])))))
  (testing "a filing without page numbers"
    (is (= "2-5" (get-in (items (filing (constantly "") entries)) ["7" :text])))))
