(ns edgar.forms.nport
  "Form N-PORT parser: the monthly portfolio of a registered fund (mutual
   funds and ETFs, not money market funds), public for the last month of each
   fiscal quarter. Registers filing-obj methods for \"NPORT-P\" and
   \"NPORT-P/A\".

   One filing covers one series (fund) of a registrant (trust), so the filings
   of a trust mix all its funds: edgar.funds/fund-filings lists those of one
   fund.

   Usage:
     (require '[edgar.forms.nport])     ; side-effectful load registers methods
     (edgar.filing/filing-obj filing)   ; => {:form \"NPORT-P\" :holdings <dataset> ...}"
  (:require [edgar.filing :as filing]
            [edgar.forms.xml :refer [parse-str find-tag find-tags child
                                     child-text parse-double-safe parse-long-safe
                                     tag-matches? xml-documents]]
            [clojure.string :as str]
            [tech.v3.dataset :as ds]))

(defn- known
  "s, or nil for the ways the form writes \"none\": N/A, and a CUSIP of zeros."
  [s]
  (when-not (or (nil? s) (re-matches #"(?i)n/?a|0+" s)) s))

(defn- attr
  [node k]
  (some-> (get-in node [:attrs k]) str/trim not-empty))

(defn- conditional
  "The value of a field that the form writes either as an element <tag> or,
   with a description of \"other\", as the attribute k of <...Conditional>."
  [node tag conditional-tag k]
  (or (child-text node tag) (attr (child node conditional-tag) k)))

;;; ---------------------------------------------------------------------------
;;; Holdings: one <invstOrSec> per position
;;; ---------------------------------------------------------------------------

(def ^:private derivative-kinds
  {"FWD" "forward" "FUT" "future" "SWP" "swap" "SWO" "swaption"
   "OPT" "option" "WAR" "warrant" "OTH" "other"})

(defn- identifiers
  "ISIN, ticker and CUSIP of an element's <identifiers> child."
  [node]
  (let [ids (child node :identifiers)
        value #(known (attr (child ids %) :value))]
    {:isin (value :isin) :ticker (value :ticker) :cusip (value :cusip)}))

(defn- derivative
  "The fields of a derivative position. The reference instrument of an option
   on a derivative is the one named first."
  [node]
  (when-let [d (first (filter map? (:content (child node :derivativeInfo))))]
    (let [reference (child d :descRefInstrmnt)
          other (find-tag reference :otherRefInst)
          kind (attr d :derivCat)]
      {:derivative (get derivative-kinds kind kind)
       :underlying (or (known (child-text other :issueTitle))
                       (known (child-text other :issuerName))
                       (known (child-text (find-tag reference :indexBasketInfo) :indexName)))
       :underlying-isin (:isin (identifiers other))
       :put-call (child-text d :putOrCall)
       :strike (parse-double-safe (known (child-text d :exercisePrice)))
       :currency-sold (child-text d :curSold)
       :amount-sold (parse-double-safe (child-text d :amtCurSold))
       :currency-purchased (child-text d :curPur)
       :amount-purchased (parse-double-safe (child-text d :amtCurPur))
       :counterparty (known (child-text (child d :counterparties) :counterpartyName))
       :notional (parse-double-safe (child-text d :notionalAmt))
       :unrealized (parse-double-safe (child-text d :unrealizedAppr))
       :expiration (some #(child-text d %) [:expDt :expDate :terminationDt :settlementDt])})))

(defn- parse-holding
  [node]
  (let [ids (identifiers node)
        debt (child node :debtSec)]
    (merge
     {:name (known (child-text node :name))
      :title (known (child-text node :title))
      :cusip (known (child-text node :cusip))
      :isin (:isin ids)
      :ticker (:ticker ids)
      :lei (known (child-text node :lei))
      :balance (parse-double-safe (child-text node :balance))
      :units (child-text node :units)
      :currency (known (conditional node :curCd :currencyConditional :curCd))
      :value (parse-double-safe (child-text node :valUSD))
      :percent (parse-double-safe (child-text node :pctVal))
      ;; a future has its own field for it
      :payoff (or (known (child-text node :payoffProfile))
                  (known (child-text (find-tag (child node :derivativeInfo) :futrDeriv) :payOffProf)))
      :asset-category (conditional node :assetCat :assetConditional :assetCat)
      :issuer-category (conditional node :issuerCat :issuerConditional :issuerCat)
      :country (known (child-text node :invCountry))
      :restricted? (= "Y" (child-text node :isRestrictedSec))
      :fair-value-level (parse-long-safe (known (child-text node :fairValLevel)))
      :maturity (or (child-text debt :maturityDt)
                    (child-text (child node :repurchaseAgrmt) :maturityDt))
      :coupon-kind (child-text debt :couponKind)
      :rate (parse-double-safe (or (child-text debt :annualizedRt)
                                   (child-text (child node :repurchaseAgrmt) :repurchaseRt)))}
     (derivative node))))

(def ^:private holding-columns
  [:name :title :cusip :isin :ticker :lei :balance :units :currency :value
   :percent :payoff :asset-category :issuer-category :country :restricted?
   :fair-value-level :maturity :coupon-kind :rate :derivative :underlying
   :underlying-isin :counterparty :notional :unrealized :expiration :put-call
   :strike :currency-sold :amount-sold :currency-purchased :amount-purchased])

(defn- holdings->dataset
  "Holdings as a dataset with the columns of holding-columns, in that order,
   also when no holding has a value for one."
  [holdings]
  (ds/new-dataset (map #(ds/new-column % (mapv % holdings)) holding-columns)))

;;; ---------------------------------------------------------------------------
;;; Fund level
;;; ---------------------------------------------------------------------------

(defn- monthly-returns
  "Total return in percent of each share class, for the three months of the
   quarter, oldest first."
  [fund-info]
  (mapv (fn [r] {:class-id (known (attr r :classId))
                 :returns (mapv #(parse-double-safe (known (attr r %))) [:rtn1 :rtn2 :rtn3])})
        (find-tags (child fund-info :returnInfo) :monthlyTotReturn)))

(defn- monthly-flows
  "Sales, reinvested distributions and redemptions of fund shares in USD, for
   the three months of the quarter, oldest first."
  [fund-info]
  (into []
        (keep (fn [tag]
                (when-let [m (child fund-info tag)]
                  (into {} (for [k [:sales :reinvestment :redemption]]
                             [k (parse-double-safe (known (attr m k)))])))))
        [:mon1Flow :mon2Flow :mon3Flow]))

(defn- nport-xml
  "The form's XML document (primary_doc.xml), or nil when there is none."
  [filing]
  (when-let [doc (let [docs (xml-documents (:files (filing/filing-index filing)))]
                   (or (first (filter #(str/starts-with? (str (:type %)) "NPORT-P") docs))
                       (first (filter #(= "primary_doc.xml" (:name %)) docs))))]
    (filing/filing-document filing (:name doc))))

(defn parse-nport
  "Parse an NPORT-P or NPORT-P/A filing map into a structured map; nil when the
   filing has no XML document. Amounts are US dollars, percentages are in
   percent (7.12, not 0.0712).

   Returns:
     {:form              \"NPORT-P\" | \"NPORT-P/A\"
      :registrant        {:cik :name :lei :file-number}, the trust
      :series            {:id :name :lei}, the fund; :id is nil for a
                         registrant without series
      :class-ids         ids of the share classes, e.g. [\"C000007773\"]
      :period-of-report  \"YYYY-MM-DD\", the day of the portfolio
      :fiscal-year-end   \"YYYY-MM-DD\"
      :final-filing?     boolean
      :total-assets :total-liabilities :net-assets
      :benchmark         the designated index of a fund that reports one
      :monthly-returns   [{:class-id :returns [m1 m2 m3]} ...]
      :monthly-flows     [{:sales :reinvestment :redemption} ...], one map per
                         month; both cover the three months up to
                         :period-of-report, oldest first
      :holdings          <tech.ml.dataset>, one row per position in the order
                         of the form, with the columns
                           :name :title :cusip :isin :ticker :lei
                           :balance :units (NS shares, PA principal amount,
                             NC contracts, OU other)
                           :currency :value :percent (of net assets)
                           :payoff (Long | Short; nil for most derivatives)
                           :asset-category (EC common equity, DBT debt, ...
                             OTHER)
                           :issuer-category (CORP, UST, MUN, ... OTHER)
                           :country
                           :restricted? :fair-value-level (1 to 3)
                           :maturity :coupon-kind :rate (debt and repos)
                           :derivative (forward, future, swap, swaption,
                             option, warrant, other)
                           :underlying :underlying-isin :counterparty
                           :notional :unrealized :expiration (derivatives)
                           :put-call :strike (options)
                           :currency-sold :amount-sold :currency-purchased
                           :amount-purchased (currency forwards)
      :total-value       sum of the :value column}"
  [filing]
  (when-let [raw (nport-xml filing)]
    (let [root (parse-str raw)
          general (find-tag root :genInfo)
          fund (find-tag root :fundInfo)
          holdings (mapv parse-holding
                         (filter #(and (map? %) (tag-matches? :invstOrSec (:tag %)))
                                 (:content (find-tag root :invstOrSecs))))
          amount #(parse-double-safe (child-text fund %))]
      {:form (or (child-text (find-tag root :headerData) :submissionType) (:form filing))
       :registrant {:cik (child-text general :regCik)
                    :name (child-text general :regName)
                    :lei (known (child-text general :regLei))
                    :file-number (child-text general :regFileNumber)}
       :series {:id (known (child-text general :seriesId))
                :name (known (child-text general :seriesName))
                :lei (known (child-text general :seriesLei))}
       :class-ids (into [] (keep #(some-> % :content first str str/trim not-empty))
                        (find-tags (find-tag root :seriesClassInfo) :classId))
       :period-of-report (child-text general :repPdDate)
       :fiscal-year-end (child-text general :repPdEnd)
       :final-filing? (= "Y" (child-text general :isFinalFiling))
       :total-assets (amount :totAssets)
       :total-liabilities (amount :totLiabs)
       :net-assets (amount :netAssets)
       :benchmark (known (child-text (find-tag fund :fundsDesignatedInfo) :nameDesignatedIndex))
       :monthly-returns (monthly-returns fund)
       :monthly-flows (monthly-flows fund)
       :holdings (holdings->dataset holdings)
       :total-value (reduce + 0.0 (keep :value holdings))})))

(doseq [form-type ["NPORT-P" "NPORT-P/A"]]
  (defmethod filing/filing-obj form-type [filing]
    (parse-nport filing)))
