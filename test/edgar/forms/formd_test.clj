(ns edgar.forms.formd-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.filing :as filing]
            [edgar.forms.formd]))

;;; The fixture is a Form D of November 2026 with two issuers (accession
;;; 0002163917-26-000002); persons and phone numbers are invented.

(def ^:private xml (delay (slurp (io/resource "fixtures/formd.xml"))))

(defn- parse [form raw]
  (with-redefs [filing/filing-index (fn [_] {:files [{:name "primary_doc.xml" :type form}]})
                filing/filing-document (fn [_ _] raw)]
    (filing/filing-obj {:form form})))

(deftest new-notice-test
  (let [r (parse "D" @xml)]
    (is (= "D" (:form r)))
    (is (= {:cik "0002163917" :name "ACON Latin America Opportunities Fund VI, L.P."
            :entity-type "Limited Partnership" :jurisdiction "ONTARIO, CANADA"
            :year-of-incorporation 2026 :over-five-years? false :previous-names []}
           (dissoc (:issuer r) :address :phone)))
    (is (= {:street1 "1133 CONNECTICUT AVENUE NW, SUITE 700" :street2 nil
            :city "WASHINGTON" :state "DC" :zip "20036"}
           (:address (:issuer r))))
    (is (= ["0002163908"] (map :cik (:co-issuers r))))
    (is (= [["Jane Doe" ["Executive Officer"] nil] ["John Roe" ["Executive Officer"] nil]]
           (map (juxt :name :relationships :clarification) (:related-persons r))))
    (is (= ["Pooled Investment Fund" "Private Equity Fund" "Decline to Disclose"]
           ((juxt :industry :fund-type :issuer-size) r)))
    (is (= ["06b" "3C" "3C.7"] (:exemptions r)))
    (is (= #{:equity :pooled-fund-interests} (:security-types r)))
    (is (= [400000000 0 400000000 0 0] ((juxt :total-offering :amount-sold :remaining
                                              :minimum-investment :investors) r)))
    (is (= [false nil nil false false false]
           ((juxt :amendment? :previous-accession-number :first-sale-date :over-one-year?
                  :business-combination? :non-accredited?) r)))
    (is (= [0 0 0 [] "2026-11-25"]
           ((juxt :sales-commissions :finders-fees :proceeds-to-insiders :sales-recipients
                  :signature-date) r)))))

(deftest amendment-test
  (testing "the fields that a first notice of a fund does not have, as other filings write them"
    (let [r (parse "D/A"
                   (-> @xml
                       (str/replace "<submissionType>D</" "<submissionType>D/A</")
                       (str/replace "<isAmendment>false</isAmendment>"
                                    "<isAmendment>true</isAmendment><previousAccessionNumber>0002125306-26-000002</previousAccessionNumber>")
                       (str/replace "<yetToOccur>true</yetToOccur>" "<value>2025-11-07</value>")
                       (str/replace "<totalOfferingAmount>400000000</" "<totalOfferingAmount>Indefinite</")
                       (str/replace "<totalRemaining>400000000</" "<totalRemaining>Indefinite</")
                       (str/replace-first #"(?s)<edgarPreviousNameList>\s*<value>None</value>"
                                          "<edgarPreviousNameList><previousName>Old Fund, L.P.</previousName>")
                       (str/replace-first #"(?s)<withinFiveYears>true</withinFiveYears>\s*<value>2026</value>"
                                          "<overFiveYears>true</overFiveYears>")
                       (str/replace "<salesCompensationList></salesCompensationList>"
                                    "<salesCompensationList><recipient><recipientName>Broker LLC</recipientName><recipientCRDNumber>42405</recipientCRDNumber><associatedBDName>None</associatedBDName><associatedBDCRDNumber>None</associatedBDCRDNumber><statesOfSolicitationList><state>CA</state><description>CALIFORNIA</description><state>NY</state><description>NEW YORK</description></statesOfSolicitationList><foreignSolicitation>false</foreignSolicitation></recipient></salesCompensationList>")))]
      (is (= ["D/A" true "0002125306-26-000002" "2025-11-07" :indefinite :indefinite]
             ((juxt :form :amendment? :previous-accession-number :first-sale-date
                    :total-offering :remaining) r)))
      (is (= [nil true ["Old Fund, L.P."]]
             ((juxt :year-of-incorporation :over-five-years? :previous-names) (:issuer r))))
      (is (= [{:name "Broker LLC" :crd "42405" :broker-dealer nil :broker-dealer-crd nil
               :states ["CA" "NY"] :foreign? false}]
             (:sales-recipients r))))))

(deftest no-xml-test
  (with-redefs [filing/filing-index (fn [_] {:files [{:name "scan.pdf" :type "D"}]})]
    (is (nil? (filing/filing-obj {:form "D"})))))
