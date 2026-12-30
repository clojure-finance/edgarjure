(ns edgar.schema
  "Malli schemas and validation helpers for the edgarjure public API.

   Usage (in edgar.api):
     (schema/validate! schema/FilingsArgs {:ticker-or-cik toc :form form ...})

   All public validate! calls throw ex-info with :type ::invalid-args on failure.
   The error message includes the human-readable Malli explanation.

   The argument schemas are closed, and callers pass every option they were
   given, so an unknown option is an error with a suggestion (\":asof should be
   spelled :as-of\") instead of being ignored."
  (:require [clojure.string :as str]
            [malli.core :as m]
            [malli.error :as me]))

;;; ---------------------------------------------------------------------------
;;; Primitive schemas
;;; ---------------------------------------------------------------------------

(def NonBlankString
  [:and :string [:fn {:error/message "must be a non-blank string"}
                 #(not (str/blank? %))]])

(def TickerOrCIK
  [:fn {:error/message "must be a non-blank ticker or CIK string, or a positive integer CIK"}
   #(or (and (string? %) (not (str/blank? %)))
        (pos-int? %))])

(def ISODate
  [:and :string [:re {:error/message "must be an ISO date string YYYY-MM-DD"}
                 #"^\d{4}-\d{2}-\d{2}$"]])

(def FormType
  [:and :string [:fn {:error/message "must be a non-blank form type string e.g. \"10-K\""}
                 #(not (str/blank? %))]])

(def ShapeKw
  [:enum {:error/message "must be :long or :wide"} :long :wide])

(def ConceptArg
  [:or
   NonBlankString
   [:sequential NonBlankString]])

(def AccessionNumber
  [:and :string [:re {:error/message "must be an accession number XXXXXXXXXX-YY-ZZZZZZ (dashes optional)"}
                 #"^(\d{10}-\d{2}-\d{6}|\d{18})$"]])

(def NonNegInt
  [:int {:min 0 :error/message "must be a non-negative integer"}])

(def TaxonomyStr
  [:and :string [:fn {:error/message "must be a non-blank taxonomy string e.g. \"us-gaap\""}
                 #(not (str/blank? %))]])

(def FrameStr
  [:and :string [:re {:error/message "must be a frame string e.g. \"CY2023Q4I\" or \"CY2023\""}
                 #"^CY\d{4}(Q[1-4]I?)?$"]])

;;; ---------------------------------------------------------------------------
;;; Function argument schemas
;;; ---------------------------------------------------------------------------

(def InitArgs
  [:map {:closed true}
   [:name-and-email NonBlankString]])

(def CompanyArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]])

(def FilingsArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form {:optional true} [:maybe FormType]]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:limit {:optional true} [:maybe NonNegInt]]
   [:include-amends? {:optional true} :boolean]])

(def FundArgs
  "e/fund: a ticker, a series id (S000002839) or a class id (C000007773)."
  [:map {:closed true}
   [:fund NonBlankString]])

(def FundFilingsArgs
  [:map {:closed true}
   [:fund NonBlankString]
   [:form {:optional true} [:maybe FormType]]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:limit {:optional true} [:maybe NonNegInt]]
   [:include-amends? {:optional true} :boolean]])

(def FilingArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form FormType]
   [:n {:optional true} NonNegInt]
   [:include-amends? {:optional true} :boolean]])

(def FactsArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:concept {:optional true} [:maybe ConceptArg]]
   [:form {:optional true} [:maybe FormType]]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:limit {:optional true} [:maybe NonNegInt]]])

(def ViewKw
  [:enum {:error/message "must be :as-reported, :normalized, :standardized or :reclassified"}
   :as-reported :normalized :standardized :reclassified])

(def IndustryKw
  [:enum {:error/message "must be :standard, :bank, :insurance or :reit"}
   :standard :bank :insurance :reit])

(def ConceptChains
  [:sequential {:error/message "must be a sequence of [label concept ...] chains"}
   [:sequential :string]])

(def StatementArgs
  "e/balance and e/cashflow."
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form FormType]
   [:shape ShapeKw]
   [:as-of {:optional true} [:maybe ISODate]]
   [:view {:optional true} [:maybe ViewKw]]
   [:concepts {:optional true} [:maybe ConceptChains]]])

(def IncomeArgs
  (conj StatementArgs [:industry {:optional true} [:maybe IndustryKw]]))

(def FinancialsArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form FormType]
   [:shape ShapeKw]
   [:as-of {:optional true} [:maybe ISODate]]
   [:view {:optional true} [:maybe ViewKw]]
   [:industry {:optional true} [:maybe IndustryKw]]])

(def RatiosArgs
  "e/ratios."
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form [:enum {:error/message "must be \"10-K\" or \"10-Q\""} "10-K" "10-Q"]]
   [:shape ShapeKw]
   [:as-of {:optional true} [:maybe ISODate]]
   [:industry {:optional true} [:maybe IndustryKw]]])

(def FrameArgs
  [:map {:closed true}
   [:concept NonBlankString]
   [:period FrameStr]
   [:taxonomy TaxonomyStr]
   [:unit NonBlankString]])

(def PanelArgs
  [:map {:closed true}
   [:tickers [:sequential TickerOrCIK]]
   [:concept {:optional true} [:maybe ConceptArg]]
   [:form FormType]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:as-of {:optional true} [:maybe ISODate]]])

(def SearchArgs
  [:map {:closed true}
   [:query NonBlankString]
   [:limit NonNegInt]])

(def SearchFilingsArgs
  [:map {:closed true}
   [:query NonBlankString]
   [:forms {:optional true} [:maybe [:sequential FormType]]]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:limit NonNegInt]])

(def FilingMap
  "What filing-content functions need from a filing map: the company and the
   accession number (every map edgarjure returns for a filing has both)."
  [:map {:error/message "must be a filing map with :cik and :accessionNumber"}
   [:cik TickerOrCIK]
   [:accessionNumber AccessionNumber]])

(def FilingMapArgs
  [:map {:closed true}
   [:filing-map FilingMap]])

(def FilingFactsArgs
  "e/filing-facts."
  [:map {:closed true}
   [:filing-map FilingMap]
   [:concept {:optional true} [:maybe ConceptArg]]
   [:axis {:optional true} [:maybe ConceptArg]]
   [:dimensions? {:optional true} [:maybe :boolean]]
   [:text-blocks? {:optional true} [:maybe :boolean]]])

(def ItemIds
  [:or [:set NonBlankString] [:sequential NonBlankString]])

(def ItemArgs
  [:map {:closed true}
   [:filing-map FilingMap]
   [:remove-tables? {:optional true} [:maybe :boolean]]
   [:exhibit-13? {:optional true} [:maybe :boolean]]])

(def ItemsArgs
  (conj ItemArgs [:only {:optional true} [:maybe ItemIds]]))

(def LatestEffectiveFilingArgs
  [:map {:closed true}
   [:ticker-or-cik TickerOrCIK]
   [:form FormType]])

(def DailyFilingsArgs
  [:map {:closed true}
   [:date [:or ISODate [:fn {:error/message "must be a YYYY-MM-DD string or a java.time.LocalDate"}
                        #(instance? java.time.LocalDate %)]]]
   [:form {:optional true} [:maybe FormType]]
   [:filter-fn {:optional true} [:maybe ifn?]]])

(def QuarterlyIndexArgs
  [:map {:closed true}
   [:year [:int {:min 1993 :error/message "must be a year from 1993 on"}]]
   [:quarter [:int {:min 1 :max 4 :error/message "must be a quarter 1-4"}]]
   [:form {:optional true} [:maybe FormType]]])

(def TablesArgs
  [:map {:closed true}
   [:filing-map FilingMap]
   [:n {:optional true} [:maybe NonNegInt]]
   [:min-rows NonNegInt]
   [:min-cols NonNegInt]])

(def FilingByAccessionArgs
  [:map {:closed true}
   [:accession-number AccessionNumber]])

;;; ---------------------------------------------------------------------------
;;; Options of functions without other arguments to check
;;; ---------------------------------------------------------------------------

(def DiskCacheArgs
  [:map {:closed true}
   [:dir {:optional true} :any]
   [:ttl-json-ms {:optional true} pos-int?]
   [:ttl-raw-ms {:optional true} pos-int?]])

(def DirArgs
  [:map {:closed true}
   [:dir {:optional true} :any]])

(def ConceptsForArgs
  [:map {:closed true}
   [:industry {:optional true} [:maybe IndustryKw]]
   [:taxonomy {:optional true}
    [:enum {:error/message "must be \"us-gaap\" or \"ifrs-full\""} "us-gaap" "ifrs-full"]]])

(def UnmappedConceptsArgs
  [:map {:closed true}
   [:top {:optional true} [:maybe NonNegInt]]])

(def SaveUnmappedArgs
  [:map {:closed true}
   [:path {:optional true} :any]])

;;; Functions that are called directly, without a wrapper in edgar.api

(def DownloadArgs
  [:map {:closed true}
   [:form {:optional true} [:maybe FormType]]
   [:limit {:optional true} [:maybe NonNegInt]]
   [:start-date {:optional true} [:maybe ISODate]]
   [:end-date {:optional true} [:maybe ISODate]]
   [:download-all? {:optional true} [:maybe :boolean]]
   [:skip-existing? {:optional true} [:maybe :boolean]]])

(def DownloadBatchArgs
  (conj DownloadArgs [:parallelism {:optional true} pos-int?]))

(def DownloadIndexArgs
  [:map {:closed true}
   [:type {:optional true} NonBlankString]
   [:quarters {:optional true} [:sequential [:int {:min 1 :max 4}]]]])

(def BatchExtractArgs
  [:map {:closed true}
   [:items {:optional true} [:maybe ItemIds]]
   [:remove-tables? {:optional true} [:maybe :boolean]]
   [:exhibit-13? {:optional true} [:maybe :boolean]]
   [:skip-existing? {:optional true} [:maybe :boolean]]])

(def BenchmarkArgs
  [:map {:closed true}
   [:statement {:optional true} [:enum :income :balance :cash-flow]]
   [:form {:optional true} [:maybe FormType]]
   [:view {:optional true} [:maybe ViewKw]]
   [:industry {:optional true} [:maybe IndustryKw]]
   [:as-of {:optional true} [:maybe ISODate]]
   [:tolerance {:optional true} number?]
   [:value-key {:optional true} :keyword]
   [:date-tolerance-days {:optional true} NonNegInt]])

;;; ---------------------------------------------------------------------------
;;; Validation helper
;;; ---------------------------------------------------------------------------

(defn validate!
  "Validate args-map against schema. Throws ex-info with :type ::invalid-args
   and a human-readable :message on failure. Returns nil on success."
  [schema args-map]
  (when-not (m/validate schema args-map)
    (let [errors (-> (m/explain schema args-map) me/with-spell-checking me/humanize)]
      (throw (ex-info (str "Invalid arguments: " errors)
                      {:type ::invalid-args
                       :args args-map
                       :errors errors})))))
