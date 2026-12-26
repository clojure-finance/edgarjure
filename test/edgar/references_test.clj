(ns edgar.references-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.core]
            [edgar.extract :as extract]
            [edgar.filing :as filing]
            [edgar.references :as references]))

;; The sentences of the references are those of real filings.

(deftest refers-to-test
  (testing "the annual report to shareholders"
    (doseq [s ["The information required by this Item is incorporated by reference to the\nsection of the same name on pages 9 through 15 of the Company's 1997 Annual\nReport to Stockholders."
               "Annual Stockholders Report, pages 6-19, incorporated herein by reference."
               "Filed as Exhibit 13.01 and incorporated herein by reference."
               "Pages 15 through 27, inclusive, of the Registrant’s Annual Report to Shareholders for the year ended December 31, 2002."
               "Please see 2002 Annual Report to Shareowners, page 27 through 42."
               "See pages 25 through 32 in the Stockholders Report."
               "Information required by this item is incorporated by reference from the Financial Review section of our 2008 Financial Report."]]
      (is (= :annual-report (references/refers-to s false)) s)))
  (testing "the proxy statement, and other exhibits"
    (is (= :proxy (references/refers-to "The information required under this item is incorporated herein by reference to the material responsive to such item in the Proxy Statement." false)))
    (is (= :proxy (references/refers-to "The information is incorporated by reference to the Regeneron Pharmaceuticals, Inc. Proxy Statement." false)))
    (is (= :exhibit (references/refers-to "This information appears under the heading \"MD&A\" on pages 1 through 14 of Exhibit 99.1 hereto, incorporated herein by reference." true))))
  (testing "the first document that is named counts"
    (is (= :annual-report (references/refers-to "See page 9 of the 2006 annual report to stockholders and the proxy statement." false))))
  (testing "not this document"
    (doseq [s ["Not applicable."
               ""
               "See our Annual Report on Form 10-K for the year ended December 31, 2002."
               "See Item 8, which is incorporated herein by reference."
               "Management's annual report on internal control over financial reporting is included in Item 8."]]
      (is (nil? (references/refers-to s false)) s)))
  (testing "a text of its own that also has a reference"
    (let [own (str/join " " (repeat 6 "The Company owns a plant in Ohio and leases two warehouses."))
          reference "See Note 9 on page 37 of the Annual Report to Shareholders."]
      (is (nil? (references/refers-to (str own " " reference) false)))
      (is (nil? (references/refers-to (str reference " " own) false)))
      (testing "is one for the MD&A when it begins with it"
        (is (= :annual-report (references/refers-to (str reference " " own) true)))
        (is (nil? (references/refers-to (str own " " reference) true))))))
  (testing "another place of the filing"
    (doseq [s ["The financial statements are set forth on pages F-1 to F-20 of this Annual Report."
               "The information required by this Item is attached as part of Appendix B."
               "OF OPERATIONS See Page F-2."
               "The information required by this Item is contained in this Form 10-K in the \"Management's Discussion and Analysis\" section on pages 9 through 25."
               "Management's Discussion is presented on pages 16 through 21 herein."]]
      (is (= :same-document (references/refers-to s false)) s))
    (testing "not a copy that is attached"
      (is (nil? (references/refers-to "The Board amended the bylaws in February. A copy of the bylaws is attached as Exhibit 3.1 to this report." false))))
    (testing "not when it is named in passing or beside a table"
      (is (nil? (references/refers-to "The Company is not a party to any legal proceedings. See however Note 11 to the financial statements on page F-20 of this report." false)))
      (is (nil? (references/refers-to (str "The following data should be read with the financial statements on page F-2 of this report. "
                                           "Sales 1,000 2,000 3,000 4,000 Income 100 200 300 400") false))))
    (testing "nor when the proxy statement has the rest"
      (is (= :proxy (references/refers-to "Officers are listed on page 11 of this report. Other information is contained in the Proxy Statement." false)))))
  (testing "a long MD&A that begins with the reference (Procter & Gamble, 0000080424-99-000027)"
    (let [own (str/join " " (repeat 100 "The Company owns a plant in Ohio and leases two warehouses."))]
      (is (= :annual-report (references/refers-to (str "The information required by this item is incorporated by reference to Financial Review, which appears on pages 14-23 of the Annual Report to Shareholders. " own) true)))
      (is (nil? (references/refers-to (str "This discussion should be read with the Annual Report to Shareholders. " own) true)))))
  (testing "the introduction to part III and the signatures do not count"
    (is (nil? (references/refers-to "None.\n\nPART III\n\nCertain information required by Part III is incorporated by reference to the definitive Proxy Statement." false)))
    (is (nil? (references/refers-to "None.\n\nSIGNATURES\n\nThis report is signed as set forth in Exhibit 24." false)))))

;;; ---------------------------------------------------------------------------
;;; The MD&A in exhibit 13
;;; ---------------------------------------------------------------------------

(defn- prose [topic]
  (str/join "\n" (repeat 12 (str "Net sales of the " topic " segment rose in the year, since prices and\nvolumes were higher than in the year before that one."))))

(def ^:private annual-report
  (str "\n<PAGE>   1\n                                  EXHIBIT 13\n\nContents\n\n"
       "9       Management's discussion and analysis\n"
       "16      Consolidated balance sheets\n"
       "20      Notes to consolidated financial statements\n\n"
       "<PAGE>   2\n\nTo our shareholders\n\n" (prose "letter") "\n\n"
       "<PAGE>   3\n\nMANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS OF\nOPERATIONS\n\n"
       (prose "first") "\n\nSELECTED FINANCIAL DATA BY SEGMENT\n\n" (prose "second")
       "\n\n<TABLE>\n<CAPTION>\n                 1997    1996\n<S>              <C>     <C>\nBacklog           120     110\n</TABLE>\n\n"
       "The information is discussed further in Management's Discussion and\nAnalysis of the prior year.\n\n"
       (str/join "\n\n" (repeat 20 (prose "third")))
       "\n\n<PAGE>   4\n\nCONSOLIDATED BALANCE SHEETS\n\nCash    12   13\n\n"
       "NOTES TO CONSOLIDATED FINANCIAL STATEMENTS\n\n" (prose "note") "\n"))

(def ^:private submission
  "A complete submission in the layout of 0000891618-98-001346."
  (str "<SEC-DOCUMENT>0000000001-98-000001.txt : 19980330\n<SEC-HEADER>x\n</SEC-HEADER>\n"
       "<DOCUMENT>\n<TYPE>10-K405\n<SEQUENCE>1\n<DESCRIPTION>FORM 10-K\n<TEXT>\n\n"
       "ITEM 1. BUSINESS\n\nWe make chips.\n\n"
       "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION\n\n"
       "The information required by this Item is incorporated by reference to the\nsection of the same name in the Company's 1997 Annual Report to Stockholders.\n\n"
       "ITEM 14. EXHIBITS, FINANCIAL STATEMENT SCHEDULES, AND REPORTS ON FORM 8-K\n\nExhibit 13.1 is incorporated by reference.\n</TEXT>\n</DOCUMENT>\n"
       "<DOCUMENT>\n<TYPE>EX-2.1\n<SEQUENCE>2\n<TEXT>\nAn agreement.\n</TEXT>\n</DOCUMENT>\n"
       "<DOCUMENT>\n<TYPE>EX-13.1\n<SEQUENCE>3\n<DESCRIPTION>ANNUAL REPORT TO STOCKHOLDERS\n<TEXT>\n" annual-report "</TEXT>\n</DOCUMENT>\n"
       "</SEC-DOCUMENT>\n"))

(defn- items [submission & opts]
  (with-redefs [filing/filing-index (fn [_] {:files [{:sequence "" :type "" :description "Complete submission text file"
                                                      :name "0000000001-98-000001.txt"}]})
                edgar.core/edgar-get (fn [_ & _] submission)]
    (apply extract/extract-items {:form "10-K405" :cik "1" :accessionNumber "0000000001-98-000001"} opts)))

(deftest exhibit-13-test
  (testing "the reference is marked; the list of exhibits is not"
    (let [m (items submission)]
      (is (= {"1" nil "7" :annual-report "14" nil} (update-vals m :refers-to)))
      (is (str/starts-with? (:text (m "7")) "The information required by this Item"))
      (testing "and does not run into the exhibits"
        (is (= "Exhibit 13.1 is incorporated by reference." (:text (m "14")))))))
  (testing "the section is found behind the table of contents, up to the balance sheet"
    (let [{:keys [text method exhibit reference refers-to]} ((items submission :exhibit-13? true) "7")]
      (is (= [:exhibit-13 "EX-13.1" nil] [method exhibit refers-to]))
      (is (str/starts-with? reference "The information required by this Item"))
      (is (str/starts-with? text "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION"))
      (is (every? #(str/includes? text %) ["first segment" "second segment" "third segment" "Backlog"]))
      (is (not-any? #(str/includes? text %) ["BALANCE SHEETS" "note segment" "letter segment"]))))
  (testing ":remove-tables? also holds for the exhibit"
    (let [text (:text ((items submission :exhibit-13? true :remove-tables? true) "7"))]
      (is (not (str/includes? text "Backlog")))
      (is (str/includes? text "third segment"))))
  (testing "an annual report without the section leaves the reference and the mark"
    (let [without (str/replace submission #"MANAGEMENT'S DISCUSSION AND ANALYSIS(?= OF FINANCIAL CONDITION AND RESULTS OF\n)" "A LOOK BACK")]
      (is (= ((items without) "7") ((items without :exhibit-13? true) "7")))
      (is (= :annual-report (:refers-to ((items without :exhibit-13? true) "7")))))))

(defn- page [n & paragraphs]
  (str (str/join (map #(str "<p>" % "</p>") paragraphs)) "<p>" n "</p><hr>"))

(deftest exhibit-13-pages-test
  (testing "the pages of the reference say where the section ends"
    (let [report (str "<html><body>" (page 8 "To our shareholders")
                      (page 9 "Financial Review" (prose "first"))
                      (page 10 "Consolidated Statements of Income" (prose "second"))
                      (page 11 (prose "third") "Report of Independent Auditors" "We have audited.")
                      (page 12 "Consolidated Balance Sheets" (prose "fourth"))
                      (page 13 "Notes") "</body></html>")
          text (fn [reference] (#'extract/mda-text report reference {}))
          with-pages (text "Incorporated by reference to \"Financial Review\" on pages 9 through 11 of the 1997 Annual Report.")]
      (is (str/starts-with? with-pages "Financial Review"))
      (is (every? #(str/includes? with-pages %) ["second segment" "third segment"]))
      (testing "before the auditors' report on the last page"
        (is (not (str/includes? with-pages "Independent Auditors"))))
      (testing "without pages, it ends at the first statement; too short then"
        (is (nil? (text "Incorporated by reference to the 1997 Annual Report.")))))))

;;; ---------------------------------------------------------------------------
;;; Where the section begins; each case is cut down from a real filing
;;; ---------------------------------------------------------------------------

(def ^:private long-prose
  (str "Results of operations. Net income increased, primarily due to higher prices, compared to the prior year.\nLiquidity is good.\n\n"
       (str/join "\n\n" (repeat 3 (prose "first")))))

(defn- text-page [n & parts] (str (str/join "\n\n" parts) "\n\n" n "\n<PAGE>\n"))

(defn- mda [report reference]
  (some-> (#'extract/mda-text report reference {}) (str/replace #"\s+" " ")))

(deftest start-of-the-section-test
  (testing "a sentence that begins with the words of the heading is none; without one, the pages count (0000950152-03-000431)"
    (let [report (str (text-page 5 "To our shareholders" (prose "letter"))
                      (text-page 6 "REVENUES" long-prose)
                      (text-page 7 (prose "second"))
                      (text-page 8 "CRITICAL ACCOUNTING POLICIES\n\nManagement's Discussion and Analysis of Operations and Financial Condition\ndiscusses the Company's consolidated financial statements, which are its own."
                                 (str/join "\n" (repeat 4 (prose "third"))))
                      (text-page 9 "CONSOLIDATED BALANCE SHEETS")
                      (text-page 10 (prose "note")))
          text (mda report "Incorporated by reference to the Annual Report to Shareholders, pages 6 through 8.")]
      (is (str/starts-with? text "REVENUES"))
      (is (str/includes? text "third segment"))
      (is (not (str/includes? text "BALANCE SHEETS")))
      (testing "and only when they read like an MD&A"
        (is (nil? (mda (str/replace report #"Results of operations[^\n]*\nLiquidity[^\n]*" "")
                       "Incorporated by reference to the Annual Report to Shareholders, pages 6 through 8."))))))
  (testing "a table of contents without page numbers (0000004904-04-000061)"
    (let [contents (str/join "\n\n" (for [company ["Ohio Power" "Texas Power" "Kentucky Power"]]
                                      (str company ":\n  Selected Financial Data\n  Management's Financial Discussion and Analysis\n  Financial Statements\n  Schedule of Debt\n  Independent Auditors' Report")))
          text (mda (str contents "\n\n" (prose "glossary") "\n\nMANAGEMENT'S FINANCIAL DISCUSSION AND ANALYSIS\n\n" long-prose "\n\nBALANCE SHEETS\n")
                    "Incorporated by reference to the 2003 Annual Reports.")]
      (is (str/starts-with? text "MANAGEMENT'S FINANCIAL DISCUSSION"))
      (is (not (str/includes? text "glossary")))))
  (testing "the page that the reference names is within the section: page headers (0000860519-03-000041)"
    (let [header "MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION"
          report (str (apply str (for [n (range 15 20)] (text-page (str "F-" n) (prose "note"))))
                      (apply str (for [n (range 20 26)] (text-page (str "F-" n) header (prose (str "page" n)) (prose "same")))))
          text (mda report "Incorporated by reference to pages F-22 and F-24 of the 2002 Annual Report.")]
      (is (every? #(str/includes? text (str "page" % " segment")) (range 20 26)))
      (is (not (str/includes? text "note segment")))))
  (testing "a \"Financial Review\" is no MD&A when the contents name one (0001193125-04-041948)"
    (let [letter (str "Financial Review\n\n" long-prose)]
      (is (some? (mda letter "See the 2003 Annual Report.")))
      (is (nil? (mda (str "Management's Discussion and Analysis  11\n\nReport of Auditors  47\n\n" letter) "See the 2003 Annual Report."))))))

;;; ---------------------------------------------------------------------------
;;; The MD&A in another place of the filing
;;; ---------------------------------------------------------------------------

(defn- extract-from [content & opts]
  (with-redefs [filing/filing-html (fn [_] content)
                filing/filing-exhibits (fn [_] [])]
    (apply extract/extract-items {:form "10-K"} opts)))

(deftest same-document-test
  (let [filing (fn [reference]
                 (str "ITEM 6. SELECTED FINANCIAL DATA\n\nThe information required by this Item is attached as Appendix A.\n\n"
                      "ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION\n\n" reference "\n\n"
                      "ITEM 15. EXHIBITS\n\nNone.\n\nAPPENDIX A\n\nSales 1 2 3\n\n"
                      "APPENDIX B\n\nMANAGEMENT'S DISCUSSION AND ANALYSIS\n\n" long-prose "\n\nAPPENDIX C\n\nBalance sheets\n"))]
    (testing "in an appendix (0000950137-04-001815)"
      (let [m (extract-from (filing "The information required by this Item is attached as part of Appendix B."))
            {:keys [text method reference refers-to]} (m "7")]
        (is (= :same-document (:refers-to (m "6"))))
        (is (= [:same-document nil] [method refers-to]))
        (is (= "The information required by this Item is attached as part of Appendix B." reference))
        (is (str/starts-with? text "MANAGEMENT'S DISCUSSION AND ANALYSIS\n"))
        (is (not (str/includes? text "APPENDIX C")))))
    (testing "also when the item names the annual report, which is not found in exhibit 13"
      (is (= :same-document (:method ((extract-from (filing "Incorporated by reference to the 2003 Annual Report to Shareholders.") :exhibit-13? true) "7")))))
    (testing "an entry of the list of exhibits is no heading"
      (let [without (str/replace (filing "Incorporated by reference to the 2003 Annual Report to Shareholders.")
                                 "MANAGEMENT'S DISCUSSION AND ANALYSIS\n" "Management's Discussion and Analysis (Exhibit 13.1)\n")]
        (is (= :annual-report (:refers-to ((extract-from without) "7")))))))
  (testing "on pages at the end, in HTML (0000950123-10-028757)"
    (let [m (extract-from (str "<html><body><p>Item 7. Management’s Discussion and Analysis</p>"
                               "<p>Management’s Discussion and Analysis included at pages F-1 through F-3 of this Annual Report is incorporated herein by reference.</p>"
                               "<p>Item 8. Financial Statements</p><p>See pages F-4 through F-6 of this Annual Report.</p><p>Item 15. Exhibits</p><p>None.</p><hr>"
                               (page "F-1" "Management’s Discussion and Analysis" long-prose)
                               (page "F-2" (prose "second")) (page "F-3" (prose "third"))
                               (page "F-4" "Consolidated Balance Sheets") (page "F-5" (prose "note")) (page "F-6" "End") "</body></html>"))]
      (is (= [:same-document :same-document] [(:method (m "7")) (:refers-to (m "8"))]))
      (is (str/includes? (:text (m "7")) "third segment"))
      (is (not (str/includes? (:text (m "7")) "Balance Sheets"))))))

(deftest index-columns-test
  (testing "an index with columns for the annual report and the proxy statement (0000109380-99-000004)"
    (let [index (str "                                            Form      Annual       Proxy\n"
                     "                                            10-K      Report       Statement\n"
                     "Item 2.  Properties .....................     6         --           --\n"
                     "Item 7.  Management's Discussion and\n"
                     "         Analysis .......................     --       2-3           --\n"
                     "Item 11. Executive Compensation .........     --        --       4, 8-11\n")
          report (str (text-page 1 (prose "letter")) (text-page 2 "Management's Comments" long-prose) (text-page 3 (prose "second"))
                      (text-page 4 "Consolidated Balance Sheets") (text-page 5 (prose "note")))]
      (is (= {"2" nil "7" :annual-report "11" :proxy} (update-vals (extract-from index) :refers-to)))
      (is (= {"2" nil "7" nil "11" nil} (update-vals (extract-from (str/replace index "Annual" "Second")) :refers-to)))
      (with-redefs [filing/filing-html (fn [_] index)
                    filing/filing-exhibits (fn [_] [{:type "EX-13" :name "13.txt"}])
                    filing/filing-document (fn [& _] report)]
        (let [{:keys [method text]} (extract/extract-item {:form "10-K"} "7" :exhibit-13? true)]
          (is (= :exhibit-13 method))
          (is (str/starts-with? text "Management's Comments"))
          (is (str/includes? text "second segment"))
          (is (not (str/includes? text "Balance Sheets"))))))))
