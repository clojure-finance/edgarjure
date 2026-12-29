(ns edgar.forms.nport-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [edgar.filing :as filing]
            [edgar.forms.nport :as nport]
            [tech.v3.dataset :as ds]))

;;; The fixture is the NPORT-P of AQR Multi-Asset Fund for September 2026
;;; (accession 0002071691-26-028503), cut down to seven of its 3,781 positions.

(def ^:private xml (delay (slurp (io/resource "fixtures/nport_p.xml"))))

(defn- parse [raw]
  (with-redefs [filing/filing-index
                (fn [_] {:files [{:name "partf.htm" :type "NPORT-EX"}
                                 {:name "primary_doc.xml" :type "NPORT-P"}]})
                filing/filing-document (fn [_ doc] (when (= "primary_doc.xml" doc) raw))]
    (filing/filing-obj {:form "NPORT-P" :cik "1444822"})))

(deftest fund-level-test
  (let [r (parse @xml)]
    (is (= "NPORT-P" (:form r)))
    (is (= {:cik "0001444822" :name "AQR Funds" :lei "549300V0TAB4ICSX2404"
            :file-number "811-22235"}
           (:registrant r)))
    (is (= {:id "S000029959" :name "AQR Multi-Asset Fund" :lei "L78U4GN0NU02PQQXU194"}
           (:series r)))
    (is (= ["C000091908" "C000091909" "C000145939"] (:class-ids r)))
    (is (= ["2026-09-30" "2026-12-31" false]
           ((juxt :period-of-report :fiscal-year-end :final-filing?) r)))
    (is (= [3951257273.36 506459699.18 3444797574.18]
           ((juxt :total-assets :total-liabilities :net-assets) r)))
    (testing "returns and flows cover three months"
      (is (= (:class-ids r) (map :class-id (:monthly-returns r))))
      (is (every? #(and (= 3 (count %)) (every? double? %)) (map :returns (:monthly-returns r))))
      (is (= 3 (count (:monthly-flows r))))
      (is (every? #(every? double? (vals %)) (:monthly-flows r))))))

(deftest holdings-test
  (let [h (:holdings (parse @xml))
        [stock bill forward future warrant swap cash :as rows] (ds/rows h {:nil-missing? true})]
    (is (= 7 (count rows)))
    (is (= [:name :title :cusip :isin :ticker :lei :balance :units]
           (take 8 (ds/column-names h))) "columns in the documented order")
    (testing "a short position in a stock"
      (is (= ["RH" "74967X103" "US74967X1037" -3364.0 "NS" "USD" -409567.0 "Short" "EC" "CORP" "US" false 1]
             ((juxt :name :cusip :isin :balance :units :currency :value :payoff :asset-category
                    :issuer-category :country :restricted? :fair-value-level) stock)))
      (is (nil? (:derivative stock))))
    (testing "debt"
      (is (= ["UST" "2027-03-18" "None" 0.0] ((juxt :issuer-category :maturity :coupon-kind :rate) bill))))
    (testing "a currency forward has both sides, and no N/A"
      (is (= ["forward" "Citibank" "CNY" 38.5 "USD" 5.77 "2026-12-16"]
             ((juxt :derivative :counterparty :currency-sold :amount-sold
                    :currency-purchased :amount-purchased :expiration) forward)))
      (is (= [nil nil nil nil] ((juxt :name :cusip :payoff :currency) forward))))
    (testing "a future has its own long or short; its currency stands in an attribute"
      (is (= ["future" "DAX Index" "Long" "EUR" 6.215895E7]
             ((juxt :derivative :underlying :payoff :currency :notional) future))))
    (testing "a warrant, with the \"other\" kinds given in attributes"
      (is (= ["warrant" "Call" 1.0 "2040-03-31" "OTHER"]
             ((juxt :derivative :put-call :strike :expiration :issuer-category) warrant))))
    (testing "a CUSIP of zeros is none"
      (is (= ["swap" nil "NLEX04611425"] ((juxt :derivative :cusip :isin) swap))))
    (is (= ["OTHER" "PLN"] ((juxt :asset-category :currency) cash)))
    (testing ":total-value sums the values"
      (is (< (Math/abs (- (:total-value (parse @xml)) (reduce + (map :value rows)))) 1e-6)))))

(deftest no-xml-test
  (with-redefs [filing/filing-index (fn [_] {:files [{:name "a.htm" :type "NPORT-P"}]})]
    (is (nil? (nport/parse-nport {:form "NPORT-P"})))))
