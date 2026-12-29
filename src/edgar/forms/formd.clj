(ns edgar.forms.formd
  "Form D parser: the notice of a private placement under Regulation D
   (venture rounds, private equity and hedge funds, real estate syndicates).
   Registers filing-obj methods for \"D\" and \"D/A\".

   Structured filings begin in 2009; earlier ones are on paper or scanned and
   give nil.

   Usage:
     (require '[edgar.forms.formd])     ; side-effectful load registers methods
     (edgar.filing/filing-obj filing)   ; => {:form \"D\" :amount-sold 69600000 ...}"
  (:require [edgar.filing :as filing]
            [edgar.forms.xml :refer [parse-str find-tag find-tags child
                                     child-text nested-text texts parse-long-safe
                                     tag-matches? xml-documents]]
            [clojure.string :as str]))

(defn- known
  "s, or nil where the form says None or N/A."
  [s]
  (when-not (or (nil? s) (re-matches #"(?i)none|n/a|-+" s)) s))

(defn- flag
  "true or false of a yes/no element, nil when it is missing."
  [s]
  (case (some-> s str/lower-case) ("true" "1") true ("false" "0") false nil))

(defn- parse-address
  [node]
  (when node
    {:street1 (child-text node :street1)
     :street2 (child-text node :street2)
     :city (child-text node :city)
     :state (child-text node :stateOrCountry)
     :zip (child-text node :zipCode)}))

(defn- parse-issuer
  [node]
  (let [year (child node :yearOfInc)]
    {:cik (child-text node :cik)
     :name (child-text node :entityName)
     :entity-type (or (known (child-text node :entityTypeOtherDesc))
                      (child-text node :entityType))
     :jurisdiction (child-text node :jurisdictionOfInc)
     ;; the form asks for the year only when it is within five years
     :year-of-incorporation (parse-long-safe (child-text year :value))
     :over-five-years? (= true (flag (child-text year :overFiveYears)))
     :previous-names (into [] (comp (mapcat #(texts % :previousName)) (keep known) (distinct))
                           [(child node :issuerPreviousNameList)
                            (child node :edgarPreviousNameList)])
     :phone (child-text node :issuerPhoneNumber)
     :address (parse-address (child node :issuerAddress))}))

(defn- parse-person
  [node]
  (let [n (child node :relatedPersonName)]
    {:name (str/join " " (keep #(known (child-text n %)) [:firstName :middleName :lastName]))
     :relationships (texts node :relationship)
     :clarification (known (child-text node :relationshipClarification))
     :address (parse-address (child node :relatedPersonAddress))}))

(defn- parse-recipient
  [node]
  {:name (known (child-text node :recipientName))
   :crd (known (child-text node :recipientCRDNumber))
   :broker-dealer (known (child-text node :associatedBDName))
   :broker-dealer-crd (known (child-text node :associatedBDCRDNumber))
   ;; <value>All States</value>, or a <state> code for each
   :states (into (texts (child node :statesOfSolicitationList) :value)
                 (texts (child node :statesOfSolicitationList) :state))
   :foreign? (flag (child-text node :foreignSolicitation))})

(def ^:private security-types
  "The boxes of item 9."
  [[:isEquityType :equity] [:isDebtType :debt]
   [:isPooledInvestmentFundType :pooled-fund-interests]
   [:isOptionToAcquireType :option-to-acquire]
   [:isSecurityToBeAcquiredType :security-to-be-acquired]
   [:isTenantInCommonType :tenant-in-common] [:isMineralPropertyType :mineral-property]
   [:isOtherType :other]])

(defn- offering-amount
  "An amount of item 13: whole dollars, or :indefinite."
  [s]
  (if (= "indefinite" (some-> s str/lower-case)) :indefinite (parse-long-safe s)))

(defn- formd-xml
  "The form's XML document (primary_doc.xml), or nil when there is none."
  [filing]
  (when-let [doc (let [docs (xml-documents (:files (filing/filing-index filing)))]
                   (or (first (filter #(= "primary_doc.xml" (:name %)) docs))
                       (first (filter #(contains? #{"D" "D/A"} (:type %)) docs))))]
    (filing/filing-document filing (:name doc))))

(defn parse-formd
  "Parse a Form D or D/A filing map into a structured map; nil when the filing
   has no XML document (before 2009). Amounts are whole US dollars.

   Returns:
     {:form                  \"D\" | \"D/A\"
      :issuer                {:cik :name :entity-type :jurisdiction
                              :year-of-incorporation :over-five-years?
                              :previous-names :phone :address}
      :co-issuers            further issuers, maps like :issuer
      :related-persons       [{:name :relationships :clarification :address}
                              ...], executive officers, directors, promoters
      :industry              e.g. \"Biotechnology\", \"Pooled Investment Fund\"
      :fund-type             of a pooled fund: \"Venture Capital Fund\", ...
      :issuer-size           range of revenue, or of net assets for a fund
      :exemptions            as coded in the form: [\"06b\" \"3C\" \"3C.1\"];
                             06b and 06c are Rule 506(b) and 506(c), 06 is
                             Rule 506 before September 2013
      :amendment?            boolean
      :previous-accession-number  of the notice that is amended
      :first-sale-date       \"YYYY-MM-DD\", nil when no sale was made yet
      :over-one-year?        whether the offering is to last longer
      :security-types        subset of #{:equity :debt :pooled-fund-interests
                              :option-to-acquire :security-to-be-acquired
                              :tenant-in-common :mineral-property :other}
      :business-combination? boolean
      :minimum-investment    long
      :total-offering        long or :indefinite
      :amount-sold           long
      :remaining             long or :indefinite
      :non-accredited?       whether non-accredited investors may take part
      :non-accredited-investors  their number so far
      :investors             number of investors so far
      :sales-commissions :finders-fees :proceeds-to-insiders  long
      :sales-recipients      [{:name :crd :broker-dealer :broker-dealer-crd
                              :states :foreign?} ...], paid for soliciting
      :signature-date        \"YYYY-MM-DD\"}"
  [filing]
  (when-let [raw (formd-xml filing)]
    (let [root (parse-str raw)
          offering (find-tag root :offeringData)
          industry (find-tag offering :industryGroup)
          size (child offering :issuerSize)
          filing-type (child offering :typeOfFiling)
          amendment (child filing-type :newOrAmendment)
          securities (child offering :typesOfSecuritiesOffered)
          amounts (child offering :offeringSalesAmounts)
          investors (child offering :investors)
          fees (child offering :salesCommissionsFindersFees)
          dollars #(parse-long-safe (nested-text %1 %2 :dollarAmount))
          form (or (child-text root :submissionType) (:form filing))]
      {:form form
       :issuer (parse-issuer (find-tag root :primaryIssuer))
       :co-issuers (mapv parse-issuer
                         (filter #(and (map? %) (tag-matches? :issuer (:tag %)))
                                 (:content (find-tag root :issuerList))))
       :related-persons (mapv parse-person (find-tags root :relatedPersonInfo))
       :industry (child-text industry :industryGroupType)
       :fund-type (nested-text industry :investmentFundType)
       :issuer-size (or (child-text size :revenueRange)
                        (child-text size :aggregateNetAssetValueRange))
       :exemptions (texts (child offering :federalExemptionsExclusions) :item)
       :amendment? (or (= true (flag (child-text amendment :isAmendment)))
                       (str/ends-with? (str form) "/A"))
       :previous-accession-number (child-text amendment :previousAccessionNumber)
       :first-sale-date (child-text (child filing-type :dateOfFirstSale) :value)
       :over-one-year? (flag (nested-text offering :durationOfOffering :moreThanOneYear))
       :security-types (into #{} (keep (fn [[tag k]] (when (flag (child-text securities tag)) k)))
                             security-types)
       :business-combination? (flag (nested-text offering :businessCombinationTransaction
                                                 :isBusinessCombinationTransaction))
       :minimum-investment (parse-long-safe (child-text offering :minimumInvestmentAccepted))
       :total-offering (offering-amount (child-text amounts :totalOfferingAmount))
       :amount-sold (parse-long-safe (child-text amounts :totalAmountSold))
       :remaining (offering-amount (child-text amounts :totalRemaining))
       :non-accredited? (flag (child-text investors :hasNonAccreditedInvestors))
       :non-accredited-investors (parse-long-safe (child-text investors :numberNonAccreditedInvestors))
       :investors (parse-long-safe (child-text investors :totalNumberAlreadyInvested))
       :sales-commissions (dollars fees :salesCommissions)
       :finders-fees (dollars fees :findersFees)
       :proceeds-to-insiders (dollars (child offering :useOfProceeds) :grossProceedsUsed)
       :sales-recipients (mapv parse-recipient
                               (find-tags (child offering :salesCompensationList) :recipient))
       :signature-date (nested-text offering :signatureBlock :signatureDate)})))

(doseq [form-type ["D" "D/A"]]
  (defmethod filing/filing-obj form-type [filing]
    (parse-formd filing)))
