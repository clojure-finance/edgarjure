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
               "Please see 2002 Annual Report to Shareowners, page 27 through 42."]]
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
               "The financial statements are set forth on pages F-1 to F-20 of this Annual Report."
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
          text (fn [reference] (#'extract/annual-report-mda report reference false))
          with-pages (text "Incorporated by reference to \"Financial Review\" on pages 9 through 11 of the 1997 Annual Report.")]
      (is (str/starts-with? with-pages "Financial Review"))
      (is (every? #(str/includes? with-pages %) ["second segment" "third segment"]))
      (testing "before the auditors' report on the last page"
        (is (not (str/includes? with-pages "Independent Auditors"))))
      (testing "without pages, it ends at the first statement; too short then"
        (is (nil? (text "Incorporated by reference to the 1997 Annual Report.")))))))
