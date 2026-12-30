(ns edgar.forms.def14a-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.filing :as filing]
            [edgar.forms.def14a :as def14a]
            [tech.v3.dataset :as ds]))

(defn- rows [html]
  (some-> (def14a/summary-compensation html) (ds/rows {:nil-missing? true}) vec))

(deftest real-table-test
  ;; Apple, proxy statement of January 2026 (0001308179-26-000008), the table
  ;; without its styles
  (with-redefs [filing/filing-html (fn [_] (slurp (io/resource "fixtures/aapl_def14a_pay.html")))
                filing/filing-xbrl-docs (fn [_] [{:name "aapl014016-def14a_htm.xml" :type "XML"}])
                filing/filing-document (fn [_ _ & _]
                                         (slurp (io/resource "fixtures/aapl_def14a_instance.xml")))]
    (let [{:keys [form executive-compensation pay-versus-performance]}
          (filing/filing-obj {:form "DEF 14A" :accessionNumber "0001308179-26-000008"})
          rs (ds/rows executive-compensation {:nil-missing? true})]
      (is (= "DEF 14A" form))
      (is (= 5 (ds/row-count pay-versus-performance)))
      (is (= [:name :position :year :salary :bonus :stock-awards :option-awards
              :non-equity-incentive :pension-change :other :total :adds-up?]
             (ds/column-names executive-compensation)))
      (is (= 12 (count rs)))
      (is (= ["Tim Cook" "Chief Executive Officer" 2025 3000000 57535293 12000000 1759518 74294811 true]
             ((juxt :name :position :year :salary :stock-awards :non-equity-incentive :other
                    :total :adds-up?) (first rs))))
      (is (= [["Tim Cook" [2025 2024 2023]] ["Kevan Parekh" [2025]] ["Kate Adams" [2025 2024 2023]]
              ["Sabih Khan" [2025]] ["Luca Maestri" [2025 2023]] ["Deirdre O’Brien" [2025 2023]]]
             (map (fn [g] [(:name (first g)) (map :year g)]) (partition-by :name rs))))
      (is (every? :adds-up? rs))
      (is (every? nil? (map :bonus rs)) "no such column"))))

;;; Layouts seen in proxy statements of 2008 to 2026, with invented people.

(defn- table [& trs]
  (str "<html><body><table>" (str/join trs) "</table></body></html>"))

(defn- tr [& cells]
  (str "<tr>" (str/join (map #(str "<td>" % "</td>") cells)) "</tr>"))

(def ^:private header
  (tr "Name and Principal Position" "Year" "Salary<br>($)" "Bonus<br>($)" "Stock Awards<br>($)<sup>(1)</sup>"
      "All Other<br>Compensation ($)" "Total ($)"))

(deftest marks-of-notes-test
  (testing "raised marks, marks in brackets and marks in cells of their own do not get into numbers and names"
    (is (= [{:name "Jane Doe" :position "Chief Executive Officer" :year 2023 :salary 500000 :bonus 0
             :stock-awards 1000000 :option-awards nil :non-equity-incentive nil :pension-change nil
             :other 25000 :total 1525000 :adds-up? true}]
           (rows (table header
                        (tr "Jane Doe<sup>4</sup><br>Chief Executive Officer (2)" "2023<sup>5</sup>" "$500,000"
                            "—" "1,000,000<sup>3</sup>" "25,000(6)" "$1,525,000")))))))

(deftest name-and-position-test
  (let [who (fn [& trs] (distinct (map (juxt :name :position) (rows (apply table header trs)))))]
    (testing "the position beside the second year"
      (is (= [["Jane Doe" "President and Chief Executive Officer"] ["John Roe" "Chief Financial Officer"]]
             (who (tr "Jane Doe" "2023" "10,000" "0" "0" "0" "10,000")
                  (tr "President and Chief" "2022" "10,001" "0" "0" "0" "10,001")
                  (tr "Executive Officer" "2021" "10,002" "0" "0" "0" "10,002")
                  (tr "John Roe" "2023" "10,003" "0" "0" "0" "10,003")
                  (tr "Chief Financial Officer" "" "" "" "" "" "")))))
    (testing "the name on a line of its own above the years, also the first one"
      (is (= [["Jane Doe" "President"] ["John Roe" "Treasurer"]]
             (who (tr "Jane Doe" "" "" "" "" "" "")
                  (tr "President" "2023" "10,000" "0" "0" "0" "10,000")
                  (tr "" "2022" "10,001" "0" "0" "0" "10,001")
                  (tr "John Roe" "" "" "" "" "" "")
                  (tr "Treasurer" "2023" "10,002" "0" "0" "0" "10,002")))))
    (testing "both on one line"
      (is (= [["Jane Q. Doe, Ph.D." "Chief Scientific Officer"]]
             (who (tr "Jane Q. Doe, Ph.D., Chief Scientific Officer" "2023" "10,000" "0" "0" "0" "10,000")))))
    (testing "a mark of a note that nothing sets apart"
      (is (= [["Jane Doe" "Co-CEO"]]
             (who (tr "Jane Doe7<br>Co-CEO8, 9" "2023" "10,000" "0" "0" "0" "10,000")))))
    (testing "the median employee of the pay ratio is no executive"
      (is (= [["Jane Doe" "President"]]
             (who (tr "Jane Doe, President" "2023" "10,000" "0" "0" "0" "10,000")
                  (tr "Median Employee" "2023" "5,000" "0" "0" "0" "5,000")))))))

(deftest years-test
  (testing "oldest year first"
    (is (= [["Jane Doe" 2021] ["Jane Doe" 2022] ["Jane Doe" 2023] ["John Roe" 2022] ["John Roe" 2023]]
           (map (juxt :name :year)
                (rows (table header
                             (tr "Jane Doe" "2021" "10,000" "0" "0" "0" "10,000")
                             (tr "President" "2022" "10,001" "0" "0" "0" "10,001")
                             (tr "" "2023" "10,002" "0" "0" "0" "10,002")
                             (tr "John Roe" "2022" "10,003" "0" "0" "0" "10,003")
                             (tr "Treasurer" "2023" "10,004" "0" "0" "0" "10,004")))))))
  (testing "all years of an executive in one row, a line for each"
    (is (= [["Jane Doe" "President" 2008 500000 520000 true] ["Jane Doe" "President" 2007 400000 415000 true]]
           (map (juxt :name :position :year :salary :total :adds-up?)
                (rows (table header
                             (tr "Jane Doe<br>President" "2008<br>2007" "$500,000<br>$400,000" "0<br>0" "0<br>0"
                                 "20,000<br>15,000" "520,000<br>415,000"))))))))

(deftest columns-test
  (testing "values and headers on different grid positions; two kinds of stock awards; a second total"
    (let [[r] (rows (table "<tr><td></td><td></td><td></td><td></td><td colspan=2>Stock Awards</td><td></td><td></td><td></td></tr>"
                           (tr "Name" "Year" "Salary" "Bonus" "Restricted" "Performance"
                               "Change in Pension Value and Nonqualified Deferred Compensation Earnings" "Total"
                               "Total Without Change in Pension Value")
                           (tr "Jane Doe, President" "2025" "100,000" "—" "200,000" "300,000" "50,000" "650,000" "600,000")))]
      (is (= [100000 0 500000 50000 650000 true]
             ((juxt :salary :bonus :stock-awards :pension-change :total :adds-up?) r)))))
  (testing "a dollar sign in a cell of its own, and an empty cell"
    (let [[r] (rows (table "<tr><td>Name</td><td>Year</td><td colspan=2>Salary</td><td colspan=2>Bonus</td><td colspan=2>Option Awards</td><td colspan=2>Total</td></tr>"
                           (tr "Jane Doe, President" "2025" "$" "100,000" "" "" "$" "50,000" "$" "150,000")))]
      (is (= [100000 nil 50000 150000 true] ((juxt :salary :bonus :option-awards :total :adds-up?) r)))))
  (testing "a sum that does not fit is marked"
    (is (= [false] (map :adds-up? (rows (table header (tr "Jane Doe" "2025" "100,000" "0" "0" "0" "900,000"))))))))

(deftest continued-table-test
  (let [rest-of-table #(str "<table>" (str/join %&) "</table>")
        doc (fn [second-table]
              (str "<html><body><table>" header
                   (tr "Jane Doe, President" "2025" "10,000" "0" "0" "0" "10,000")
                   "</table>" second-table "</body></html>"))]
    (testing "after a page break, with the header again or without"
      (doseq [h [header ""]]
        (is (= ["Jane Doe" "John Roe"]
               (map :name (rows (doc (rest-of-table h (tr "John Roe, Treasurer" "2025" "9,000" "0" "0" "0" "9,000")))))))))
    (testing "another table of the same width is not part of it"
      (is (= ["Jane Doe"]
             (map :name (rows (doc (rest-of-table (tr "Grant" "2025" "1,000" "2,000" "3,000" "4,000" "5,000"))))))))))

(deftest no-table-test
  (is (nil? (rows (table (tr "Name" "Fees Earned" "Total") (tr "Jane Doe" "10,000" "10,000")))) "directors")
  (is (nil? (rows "Summary Compensation Table in plain text")))
  (is (nil? (def14a/summary-compensation nil))))

;;; ---------------------------------------------------------------------------
;;; Pay versus performance
;;; ---------------------------------------------------------------------------

(defn- pay-rows
  "The rows of pay-versus-performance for an instance document among the
   fixtures."
  [fixture]
  (with-redefs [filing/filing-xbrl-docs (fn [_] [{:name "proxy_htm.xml" :type "XML"}])
                filing/filing-document (fn [_ _ & _] (slurp (io/resource (str "fixtures/" fixture))))]
    (let [d (def14a/pay-versus-performance {:accessionNumber "x"})]
      ;; a column of amounts with and without cents is one of doubles
      [(ds/column-names d)
       (mapv #(update-vals % (fn [v] (if (number? v) (double v) v)))
             (ds/rows d {:nil-missing? true}))])))

(deftest pay-versus-performance-test
  (testing "Apple, proxy statement of January 2026: five years, one chief executive"
    ;; the pay-versus-performance facts of the instance the SEC extracted
    (let [[columns rows] (pay-rows "aapl_def14a_instance.xml")]
      (is (= [:start :end :peo :peo-total :peo-actually-paid :neo-average-total
              :neo-average-actually-paid :tsr :peer-tsr :net-income :measure-name :measure]
             columns))
      (is (= ["2025-09-27" "2024-09-28" "2023-09-30" "2022-09-24" "2021-09-25"] (map :end rows)))
      (is (= {:start "2024-09-29" :end "2025-09-27" :peo "Mr. Cook" :peo-total 74294811.0
              :peo-actually-paid 108423733.0 :neo-average-total 23812358.0
              :neo-average-actually-paid 34125743.0 :tsr 233.88 :peer-tsr 279.51
              :net-income 112010000000.0 :measure-name "Net Sales" :measure 416161000000.0}
             (first rows)))
      (is (= #{"Mr. Cook"} (set (map :peo rows)))
          "not the other executives, whom the filing names under the same concept")
      (is (= [131.69 135.59 155.24 207.59 233.88] (reverse (map :tsr rows))))))
  (testing "Primo Brands, proxy statement of 2026 (0001140361-26-009985): two chief executives in a year"
    (let [[_ rows] (pay-rows "primo_def14a_instance.xml")]
      (is (= [["2025-12-31" "Mr. Rietbroek" 6590162.0 -4592853.0]
              ["2025-12-31" "Mr. Foss" 14908092.0 16071378.0]
              ["2024-12-31" "Mr. Rietbroek" 25990984.0 29930013.0]]
             (map (juxt :end :peo :peo-total :peo-actually-paid) rows))
          "a row for each, named after the member the pay is tagged with")
      (is (= [[2223162.0 65.43 96.13 75600000.0] [2223162.0 65.43 96.13 75600000.0]
              [5650276.0 121.05 94.56 -12600000.0]]
             (map (juxt :neo-average-total :tsr :peer-tsr :net-income) rows))
          "what holds for the company stands in both rows; the profit is the one the filing tags")
      (is (= #{"Adjusted EBITDA"} (set (map :measure-name rows))))))
  (testing "a filing without the tags, or without XBRL"
    (with-redefs [filing/filing-xbrl-docs (fn [_] [])]
      (is (zero? (ds/row-count (def14a/pay-versus-performance {:accessionNumber "x"})))))
    (with-redefs [filing/filing-xbrl-docs (fn [_] [{:name "proxy_htm.xml" :type "XML"}])
                  filing/filing-document (fn [_ _ & _] (slurp (io/resource "fixtures/aapl_10k_instance.xml")))]
      (is (zero? (ds/row-count (def14a/pay-versus-performance {:accessionNumber "x"})))))))

(deftest chief-names-test
  (let [rows #'def14a/performance-rows
        fact (fn [concept value & {:keys [dimensions start end]
                                   :or {dimensions {} start "2025-01-01" end "2025-12-31"}}]
               (merge {:taxonomy "ecd" :concept concept :dimensions dimensions :start start :end end
                       :val nil :text nil}
                      (if (string? value) {:text value} {:val value})))
        person (fn [member] {"ecd:IndividualAxis" member})]
    (testing "one name in the filing, stated for the latest year only: it holds for every year"
      (is (= ["Ms. Reyes" "Ms. Reyes"]
             (map :peo (rows [(fact "PeoTotalCompAmt" 10)
                              (fact "PeoName" "Ms.  Reyes")
                              (fact "PeoTotalCompAmt" 9 :start "2024-01-01" :end "2024-12-31")])))))
    (testing "names stated up to the day each one left: those within the year"
      (is (= ["Ann Ito, Mr. Okafor" "Ann Ito"]
             (map :peo (rows [(fact "PeoTotalCompAmt" 10)
                              (fact "PeoName" "Ann Ito" :end "2025-04-30")
                              (fact "PeoName" "Mr. Okafor")
                              (fact "PeoName" "Ann Ito" :end "2024-12-31")
                              (fact "PeoTotalCompAmt" 9 :start "2024-01-01" :end "2024-12-31")])))))
    (testing "pay per person: the name tagged for the member, else the words of the member"
      (is (= [["Dana Whitfield" 7] ["Luis J. Ortega" 5]]
             (map (juxt :peo :peo-total)
                  (rows [(fact "PeoTotalCompAmt" 7 :dimensions (person "co:WhitfieldMember"))
                         (fact "PeoTotalCompAmt" 5 :dimensions (person "co:LuisJ.OrtegaMember"))
                         (fact "PeoTotalCompAmt" 0 :dimensions (person "co:FormerChiefMember"))
                         (fact "PeoName" "Dana Whitfield"
                               :dimensions (merge (person "co:WhitfieldMember")
                                                  {"ecd:ExecutiveCategoryAxis" "ecd:PeoMember"}))
                         (fact "PeoName" "Sam Finance"
                               :dimensions (merge (person "co:FinanceMember")
                                                  {"ecd:ExecutiveCategoryAxis" "ecd:NonPeoNeoMember"}))])))
          "a person without pay in the year has no row"))
    (testing "a pay stated with and without the person is one row"
      (is (= [["Kim Sato" 12]]
             (map (juxt :peo :peo-total)
                  (rows [(fact "PeoTotalCompAmt" 12)
                         (fact "PeoTotalCompAmt" 12 :dimensions (person "co:KimSatoMember"))])))))
    (testing "no name tagged at all"
      (is (= [nil] (map :peo (rows [(fact "PeoTotalCompAmt" 3)])))))))
