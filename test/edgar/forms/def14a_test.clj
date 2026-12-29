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
  (with-redefs [filing/filing-html (fn [_] (slurp (io/resource "fixtures/aapl_def14a_pay.html")))]
    (let [{:keys [form executive-compensation]} (filing/filing-obj {:form "DEF 14A"})
          rs (ds/rows executive-compensation {:nil-missing? true})]
      (is (= "DEF 14A" form))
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
