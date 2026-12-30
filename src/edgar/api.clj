(ns edgar.api
  "Unified power-user entry point for edgarjure.
   Require as: (require '[edgar.api :as e])

   Design principles:
   - Every function accepts ticker or CIK interchangeably
   - Keyword args throughout; no positional form/type args — a single options
     map also works everywhere: (e/income \"AAPL\" {:form \"10-Q\"})
   - nth-style lookups (:n on e/filing and e/tables) return nil out of range, never throw
   - Sensible defaults for taxonomy (us-gaap), unit (USD), form (10-K)
   - :concept accepts a string or a collection of strings
   - An unknown option throws (with a suggestion for a misspelled one)
   - Functions that return datasets always return tech.ml.dataset, never seq-of-maps"
  (:require [edgar.core :as core]
            [edgar.company :as company]
            [edgar.filings :as filings]
            [edgar.filing :as filing]
            [edgar.forms]
            [edgar.forms.def14a :as def14a]
            [edgar.funds :as funds]
            [edgar.extract :as extract]
            [edgar.instance :as instance]
            [edgar.xbrl :as xbrl]
            [edgar.financials :as financials]
            [edgar.ratios :as ratios-ns]
            [edgar.reclass :as reclass]
            [edgar.dataset :as dataset]
            [edgar.tables :as tables-ns]
            [edgar.fsds :as fsds]
            [edgar.schema :as schema]))

;;; ---------------------------------------------------------------------------
;;; Identity
;;; ---------------------------------------------------------------------------

(defn init!
  "Set the SEC User-Agent identity required for all HTTP requests.
   Must be called once before any other function.
   Example: (e/init! \"Your Name your@email.com\")"
  [name-and-email]
  (schema/validate! schema/InitArgs {:name-and-email name-and-email})
  (core/set-identity! name-and-email))

;;; ---------------------------------------------------------------------------
;;; Disk cache (opt-in)
;;; ---------------------------------------------------------------------------

(defn enable-disk-cache!
  "Enable the persistent on-disk HTTP cache (off by default). Responses are
   stored under :dir (default ~/.edgarjure/http-cache) and reused across
   sessions: JSON endpoints and the daily-changing full-index/daily-index
   files for 24 h, raw filing documents for 30 days (published filings are
   immutable).
   Options: :dir, :ttl-json-ms, :ttl-raw-ms.
   Example: (e/enable-disk-cache!)"
  [& {:as opts}]
  (schema/validate! schema/DiskCacheArgs (or opts {}))
  (core/enable-disk-cache! opts))

(defn disable-disk-cache!
  "Disable the on-disk HTTP cache (cached files are kept on disk)."
  []
  (core/disable-disk-cache!))

(defn clear-disk-cache!
  "Delete all entries from the on-disk HTTP cache. Returns the number of
   entries removed. Options: :dir (defaults to the enabled/default dir)."
  [& {:as opts}]
  (schema/validate! schema/DirArgs (or opts {}))
  (core/clear-disk-cache! opts))

(defn disk-cache-stats
  "Return {:dir :entries :bytes} for the on-disk cache, or nil when disabled."
  []
  (core/disk-cache-stats))

(defn enable-fsds!
  "Enable the local SEC Financial Statement Data Sets quarter cache (off by
   default). When enabled, the income statement's :view :reclassified augments
   its reclassification with two things the companyfacts API cannot provide,
   per 10-K period: statement placement (does this filer present D&A as its
   own income statement line? then its cost of revenue is not stripped) and
   extension-tag operands (e.g. AMZN's Fulfillment / Technology & content lines, folded
   into SG&A and R&D).
   Quarter zips (50-130 MB each) download on first use into :dir (default
   ~/.edgarjure/fsds) and are shared across all companies. FSDS operands
   apply to 10-K periods only: 10-Q queries never trigger quarter downloads
   (the annual rows they build for Q4/LTM derivation are reclassified
   without FSDS, so a derived Q4 never mixes the two rule regimes).
   A lookup that fails throws (:type :edgar.financials/fsds-lookup-failed),
   since the values would otherwise be those without FSDS. For a quarter that
   the SEC has not published yet a warning is printed instead.
   Options: :dir.
   Example: (e/enable-fsds!)"
  [& {:as opts}]
  (schema/validate! schema/DirArgs (or opts {}))
  (fsds/enable-cache! opts))

(defn disable-fsds!
  "Disable the FSDS quarter cache (cached files are kept on disk)."
  []
  (fsds/disable-cache!))

;;; ---------------------------------------------------------------------------
;;; Company
;;; ---------------------------------------------------------------------------

(defn cik
  "Resolve a ticker to a zero-padded 10-digit CIK string, or normalise a CIK.
   Accepts integer CIKs (320193) and share-class dots (\"BRK.B\").
   (e/cik \"AAPL\") => \"0000320193\""
  [ticker-or-cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik ticker-or-cik})
  (company/company-cik ticker-or-cik))

(defn ticker
  "Reverse lookup: CIK (integer or string) → ticker, or nil when the CIK has
   no listed ticker. For several share classes the primary listing is
   returned. (e/ticker 1652044) => \"GOOGL\""
  [cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik cik})
  (company/cik->ticker cik))

(defn company
  "Return full SEC submissions metadata map for a company.
   Accepts ticker or CIK."
  [ticker-or-cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik ticker-or-cik})
  (company/get-company ticker-or-cik))

(defn company-name
  "Return the company name string for a ticker or CIK."
  [ticker-or-cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik ticker-or-cik})
  (company/company-name ticker-or-cik))

(defn company-metadata
  "Return a shaped metadata map for a company. Richer than (e/company ...).
   Extracts SIC, exchanges, addresses, fiscal year end, EIN, phone, website,
   former names, and more from the SEC submissions endpoint.
   Accepts ticker or CIK.

   Example:
     (e/company-metadata \"AAPL\")
     ;=> {:cik \"0000320193\" :name \"Apple Inc.\" :tickers [\"AAPL\"]
     ;    :exchanges [\"Nasdaq\"] :sic \"3571\"
     ;    :sic-description \"Electronic Computers\"
     ;    :entity-type \"operating\" :category \"Large accelerated filer\"
     ;    :state-of-inc \"CA\" :fiscal-year-end \"0926\"
     ;    :ein \"942404110\" :phone \"(408) 996-1010\"
     ;    :addresses {:business {:street1 ... :city ... :state ... :zip ...}
     ;                :mailing  {:street1 ... :city ... :state ... :zip ...}}
     ;    :former-names [{:name \"APPLE INC\" :from \"2007-01-10\" :to \"2019-08-05\"} ...]}"
  [ticker-or-cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik ticker-or-cik})
  (company/company-metadata ticker-or-cik))

(defn search
  "Search EDGAR entities (companies, funds, individual filers) by current
   name, best match first; ticker and CIK queries match too.
   Returns a vector of {:cik \"0000320193\" :name \"Apple Inc.\" :tickers [\"AAPL\"]}.
   Options:
     :limit - max results (default 10; the SEC endpoint returns at most 10)"
  [query & {:keys [limit] :or {limit 10} :as opts}]
  (schema/validate! schema/SearchArgs (assoc opts :query query :limit limit))
  (company/search-companies query :limit limit))

;;; ---------------------------------------------------------------------------
;;; Filings
;;; ---------------------------------------------------------------------------

(defn filings
  "Return a lazy seq of filing metadata maps for a company.
   Keys are EDGAR's own camelCase field names, passed through as keywords —
   :filingDate :reportDate :accessionNumber :primaryDocument :form
   :isInlineXBRL … — plus :cik and :url; there are no kebab-case aliases
   (a lookup like :filing-date is simply nil).
   Options:
     :form            - form type string e.g. \"10-K\" \"10-Q\" \"8-K\" \"4\"
     :start-date      - \"YYYY-MM-DD\"
     :end-date        - \"YYYY-MM-DD\"
     :limit           - max results
     :include-amends? - include amended filings e.g. 10-K/A (default false;
                        with :form, its amendments match too: :form \"10-K\"
                        also returns \"10-K/A\"); an amendment :form
                        (\"10-K/A\") returns the amendments themselves
                        regardless"
  [ticker-or-cik & {:keys [form start-date end-date limit include-amends?]
                    :or {include-amends? false} :as opts}]
  (schema/validate! schema/FilingsArgs (assoc opts :ticker-or-cik ticker-or-cik))
  (filings/get-filings ticker-or-cik
                       :form form
                       :start-date start-date
                       :end-date end-date
                       :limit limit
                       :include-amends? include-amends?))

(defn filing
  "Return the latest filing of a given form type for a company.
   Options:
     :form            - form type string (default \"10-K\")
     :n               - return the nth latest (0-indexed, default 0)
     :include-amends? - include amended filings (default false; the :form's
                        amendments match too: :form \"10-K\" also returns
                        \"10-K/A\"); an amendment :form (\"10-K/A\") returns
                        the amendments themselves regardless"
  [ticker-or-cik & {:keys [form n include-amends?] :or {form "10-K" n 0 include-amends? false}
                    :as opts}]
  (schema/validate! schema/FilingArgs (assoc opts :ticker-or-cik ticker-or-cik :form form))
  (nth (filings/get-filings ticker-or-cik :form form :include-amends? include-amends? :limit (inc n)) n nil))

(defn latest-effective-filing
  "Return the most recent effective filing for a company and form type.
   If an amendment (e.g. 10-K/A) is newer than the original, it is returned instead.
   Options:
     :form - form type string (default \"10-K\")"
  [ticker-or-cik & {:keys [form] :or {form "10-K"} :as opts}]
  (schema/validate! schema/LatestEffectiveFilingArgs (assoc opts :ticker-or-cik ticker-or-cik :form form))
  (filings/latest-effective-filing ticker-or-cik :form form))

(defn filings-dataset
  "Return a filing index for a company as a tech.ml.dataset.
   Same options as e/filings."
  [ticker-or-cik & {:as opts}]
  (schema/validate! schema/FilingsArgs (assoc opts :ticker-or-cik ticker-or-cik))
  (apply dataset/get-filings-dataset ticker-or-cik (mapcat identity opts)))

(defn search-filings
  "Full-text search across EDGAR filings (2001 onward).
   Options:
     :forms      - vector of form types e.g. [\"10-K\" \"10-Q\"]; EFTS also
                   returns their amendments (\"8-K\" matches 8-K/A)
     :start-date - \"YYYY-MM-DD\" (alone: through today)
     :end-date   - \"YYYY-MM-DD\" (alone: from 2001-01-01)
     :limit      - max results (default 10)
   Returns a lazy seq of one map per FILING (EFTS indexes documents; a filing
   whose exhibits also match appears once, best-scoring document first).
   Each map is the raw EFTS source map (:adsh :ciks :display_names :root_forms
   :file_date :period_ending :items :sics ...) plus
     :accessionNumber - dashed accession number
     :cik             - zero-padded 10-digit CIK of the first filer
     :form            - form type
     :filingDate      - \"YYYY-MM-DD\"
     :companyName     - first display name
     :document        - file name of the matching document
     :url             - archive URL of the matching document
   so results work with e/html, e/text, e/filing-by-accession. EFTS caps
   result offsets at 10,000."
  [query & {:keys [forms start-date end-date limit] :or {limit 10} :as opts}]
  (schema/validate! schema/SearchFilingsArgs (assoc opts :query query :limit limit))
  (filings/search-filings query
                          :forms forms
                          :start-date start-date
                          :end-date end-date
                          :limit limit))

(defn daily-filings
  "Return a lazy seq of all filings submitted on a given date.

   date — a java.time.LocalDate or a \"YYYY-MM-DD\" string.
   Options:
     :form      — filter by form type e.g. \"10-K\" \"8-K\" \"4\"
     :filter-fn — arbitrary predicate applied to each result map

   Built from the EDGAR daily master index — complete, one map per filing.
   :form is an exact match (\"8-K\" excludes \"8-K/A\"). Returns an empty seq
   for weekends, holidays, future dates, and the current day until the SEC
   publishes its index (around 10 pm ET).

   Each result map has:
     :accessionNumber — dashed accession number
     :form            — form type string
     :filingDate      — \"YYYY-MM-DD\"
     :cik             — zero-padded 10-digit CIK of the first listed filer
                        (index order: for a Form 4 often the reporting
                        owner, not the issuer — filter on :filers instead)
     :companyName     — that filer's name
     :filers          — every filer as {:cik :name} (e.g. Form 4 issuer and owner)
   The maps work directly with e/html, e/text, e/items, e/obj; call
   e/filing-by-accession for :primaryDocument, :url and filer roles. For 8-K
   item filters use e/search-filings (its hits carry :items). Throws when
   the SEC refuses access (e.g. a missing or blocked User-Agent) rather
   than returning an empty day.

   Examples:
     ;; All filings on a date
     (e/daily-filings \"2026-03-10\")

     ;; Only 8-Ks
     (e/daily-filings \"2026-03-10\" :form \"8-K\")

     ;; Form 4s involving Apple, as issuer or as reporting owner
     (e/daily-filings \"2026-03-10\" :form \"4\"
                      :filter-fn (fn [f] (some #(= \"0000320193\" (:cik %)) (:filers f))))

     ;; Works with java.time.LocalDate too
     (e/daily-filings (java.time.LocalDate/of 2026 3 10))"
  [date & {:keys [form filter-fn] :as opts}]
  (schema/validate! schema/DailyFilingsArgs (assoc opts :date date))
  (filings/get-daily-filings date :form form :filter-fn filter-fn))

(defn quarterly-index
  "Return every filing in an EDGAR quarterly full index (1993 onward) as a
   lazy seq of {:cik :company-name :form-type :date-filed :filename} maps,
   :cik zero-padded. Built from master.idx (30-60 MB, not held in the
   in-memory cache; the opt-in disk cache applies).
   Options:
     :form - keep only this exact form type (\"10-K\" excludes \"10-K/A\")
   Example: (e/quarterly-index 2025 4 :form \"10-K\")"
  [year quarter & {:keys [form] :as opts}]
  (schema/validate! schema/QuarterlyIndexArgs (assoc opts :year year :quarter quarter))
  (filings/get-quarterly-index year quarter :form form))

;;; ---------------------------------------------------------------------------
;;; Filing content
;;; ---------------------------------------------------------------------------

(defn fund
  "Look up a mutual fund or ETF by ticker, series id or class id. A fund is a
   series of a trust, and the trust has the CIK; e/cik does not know fund
   tickers. Returns nil for a fund that the SEC's list does not have (it
   leaves out unit trusts such as SPY, which are companies to the SEC: use
   e/filings).
   Example:
     (e/fund \"VOO\")
     ;=> {:cik \"0000036405\" :series-id \"S000002839\" :class-id \"C000092055\"
     ;    :ticker \"VOO\" :classes [{:class-id \"C000007773\" :ticker \"VFINX\"} ...]}"
  [ticker-or-id]
  (schema/validate! schema/FundArgs {:fund ticker-or-id})
  (funds/fund ticker-or-id))

(defn fund-filings
  "Return a lazy seq of the filings of one fund, newest first; e/filings with
   the CIK of the trust mixes those of all its funds. The maps work with
   e/html, e/obj and the other functions on filings.
   Takes a ticker, a series id (\"S000002839\") or a class id. Throws for an
   unknown ticker.
   Options:
     :form            - exact form type: \"NPORT-P\" (portfolio), \"N-CSR\"
                        (annual report), \"485BPOS\" (prospectus), ...
     :start-date      - \"YYYY-MM-DD\"; filed on or after it
     :end-date        - \"YYYY-MM-DD\"; filed on or before it
     :include-amends? - also amendments (default false; implied when :form is
                        one)
     :limit           - at most n filings
   Example: the latest public portfolio of a fund
     (-> (e/fund-filings \"VOO\" :form \"NPORT-P\") first e/obj :holdings)"
  [ticker-or-id & {:keys [form start-date end-date include-amends? limit]
                   :or {include-amends? false} :as opts}]
  (schema/validate! schema/FundFilingsArgs (assoc opts :fund ticker-or-id))
  (funds/fund-filings ticker-or-id :form form :start-date start-date :end-date end-date
                      :include-amends? include-amends? :limit limit))

(defn filing-by-accession
  "Hydrate a filing map from an accession number string.
   Accepts dashed (\"XXXXXXXXXX-YY-ZZZZZZ\") or undashed format.
   Returns {:cik :accessionNumber :form :primaryDocument :filingDate :url :filers},
   ready for e/html, e/text, e/items, e/obj, etc. :cik is the company the
   filing is about (Filer, else Subject, Issuer, Reporting, Filed by) — not the
   filing agent that submitted it; :filers lists every entity on the filing
   index as {:name :role :cik}. CIKs are zero-padded 10-digit strings.
   Example: (e/filing-by-accession \"0000320193-23-000106\")"
  [accession-number]
  (schema/validate! schema/FilingByAccessionArgs {:accession-number accession-number})
  (filing/filing-by-accession accession-number))

(defn html
  "Fetch the primary document of a filing as a string: HTML for most forms,
   XML for the structured forms (3/4/5, 13F, 13D/G — use e/obj to parse
   them), plain text for pre-2001 filings, without their exhibits."
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-html filing-map))

(defn text
  "Fetch the primary document of a filing as plain text (markup stripped;
   scripts, styles and comments dropped). Paragraphs are separated by a
   blank line, table rows by a line break and table cells by a space. A
   plain-text filing keeps its own lines, without the SGML tags. The page
   headers and footers that the filing repeats at its page breaks are left
   out, and so are its links to the table of contents; page numbers stay."
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-text filing-map))

(defn items
  "Extract item sections from a filing.
   Returns a map of item-id → {:title \"...\" :text \"...\" :method ...}.
   The :text of an HTML filing is laid out like that of e/text; plain-text
   filings keep their own lines, without the SGML tags and the page
   numbers. A paragraph that runs over a page is in one piece, and the page
   headers of the filing are left out.
   In a filing without item headings, whose index gives the pages of each
   item, an item has the text of those pages, :method :cross-reference-index,
   :pages and :index-entry (see edgar.extract/extract-items). In a 10-K in
   an order of its own, an item that neither a heading nor such pages give is
   the section that the table of contents links to under the title of the
   item: :method :contents-links.
   An item whose text is elsewhere has :refers-to, which is :annual-report,
   :proxy, :exhibit or :same-document (\"See page F-1\"); its :text is only the
   reference then. An MD&A at the end of the filing itself, such as in an
   appendix, is taken from there: :method :same-document, with :reference.
   Where the text matters, leave out the items that are only a reference:
   (remove (comp :refers-to val) items).
   A 10-K that numbers its items in its own way (MD&A as Item 6) has them
   under their usual ids; :original-id is the number in the filing.
   Options:
     :only           - set of item ids to extract e.g. #{\"7\" \"1A\"} (default all)
     :remove-tables? - leave the text of tables out, except rows that hold
                       sentences (default false)
     :exhibit-13?    - take the MD&A from the annual report in exhibit 13 when
                       the item refers to it (default false): :method
                       :exhibit-13, with :exhibit (\"EX-13.1\") and :reference
   10-Q ids carry their part: \"I-1\"..\"I-4\", \"II-1\"..\"II-6\" (\"I-2\" is MD&A);
   ids are normalized, so \"i 2\" also works."
  [filing-map & {:keys [only remove-tables? exhibit-13?]
                 :or {remove-tables? false exhibit-13? false} :as opts}]
  (schema/validate! schema/ItemsArgs (assoc opts :filing-map filing-map))
  (extract/extract-items filing-map
                         :items only
                         :remove-tables? remove-tables?
                         :exhibit-13? exhibit-13?))

(defn item
  "Extract a single item section from a filing.
   Returns {:title \"...\" :text \"...\" :method ...} or nil. The options are
   :remove-tables? and :exhibit-13?, see items.
   (e/item f \"7\")  => {:title \"Management's Discussion...\" :text \"...\" :method :html-heading-boundaries}
   (e/item f \"7\" :exhibit-13? true)"
  [filing-map item-id & {:keys [remove-tables? exhibit-13?]
                         :or {remove-tables? false exhibit-13? false} :as opts}]
  (schema/validate! schema/ItemArgs (assoc opts :filing-map filing-map))
  (extract/extract-item filing-map item-id
                        :remove-tables? remove-tables?
                        :exhibit-13? exhibit-13?))

(defn obj
  "Parse a filing into a structured form-specific map via the filing-obj
   multimethod, dispatching on :form: Forms 3/4/5 (and amendments), 13F-HR,
   Schedule 13D/G, NPORT-P (the portfolio of a fund), D (a private
   placement) and DEF 14A (executive pay). Other forms return {:form ...
   :raw-html ...}; extend with (defmethod edgar.filing/filing-obj \"FORM\"
   [f] ...)."
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-obj filing-map))

(defn exec-comp
  "Return the Summary Compensation Table of a filing, the pay of the top
   executives, as a dataset with one row per executive and fiscal year, or nil
   when none is found. For proxy statements (DEF 14A, from 2007 on), and for a
   10-K that has the table in its Item 11.
   Columns: :name :position :year :salary :bonus :stock-awards :option-awards
   :non-equity-incentive :pension-change :other :total :adds-up?
   Amounts are whole US dollars; a dash in the table is 0, nil means no such
   column, an empty cell or N/A. The table is read from plain HTML, which
   every company lays out differently: :adds-up? says whether the parts sum to
   the total. Where it is false, the filing has a slip or was read wrongly.
   Example:
     (e/exec-comp (e/filing \"AAPL\" :form \"DEF 14A\"))"
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (def14a/executive-compensation filing-map))

(defn pay-vs-performance
  "Return the pay-versus-performance table of a proxy statement as a dataset,
   one row per fiscal year, newest first: what the chief executive and the
   other named executives were paid, beside the return of the stock and the
   profit of the company. Proxy statements have this table since 2023, with
   up to five years in it, and tag it in XBRL; a filing without the tags
   gives an empty dataset.
   Columns: :start :end (the fiscal year), :peo (name of the chief
   executive; a year with two of them has a row for each), :peo-total (total
   of the Summary Compensation Table), :peo-actually-paid (the total with
   stock and option awards at their value of the year), :neo-average-total
   and :neo-average-actually-paid (the same for the other named executives,
   on average), :tsr and :peer-tsr (value of 100 dollars put into the stock,
   and into the peer group, at the start of the table's first year),
   :net-income, and :measure-name with :measure (the measure the company
   picked as the most important one for its pay, and its value).
   Example:
     (e/pay-vs-performance (e/filing \"AAPL\" :form \"DEF 14A\"))"
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (def14a/pay-versus-performance filing-map))

(defn filing-facts
  "Return the XBRL facts of one filing as a dataset, read from its instance
   document; an empty dataset when the filing has none (XBRL starts in 2009
   for the largest companies). e/facts has one value per concept and period
   and only the standard tags; a filing has more:
     - the same concept broken down along an axis: revenue by segment,
       product or country, debt by instrument, shares by class
     - the tags a company defines for itself (:taxonomy is then its own
       prefix, such as \"aapl\")
     - the data of the cover page (:taxonomy \"dei\"), and text facts
     - forms that e/facts does not cover, such as a proxy statement
   Columns:
     :taxonomy   - prefix of the concept: \"us-gaap\", \"ifrs-full\", \"dei\",
                   \"srt\", \"ecd\" ..., or the company's own
     :concept    - name of the concept, \"Assets\"
     :dimensions - {axis member}, names as in the filing:
                   {\"us-gaap:StatementBusinessSegmentsAxis\"
                    \"aapl:AmericasSegmentMember\"}; {} for a value of the
                   whole company
     :unit       - \"USD\", \"shares\", \"USD/shares\", \"pure\" ..., as in
                   e/facts; nil for text
     :start :end - the period; :start is nil for a point in time
     :val        - the number of a numeric fact, else nil
     :text       - the text of any other fact, else nil
     :decimals   - how exact :val is, as the filing states it: -6 is rounded
                   to millions; nil when not stated
   The facts come in the order of the filing, the comparative figures of
   earlier periods among them.
   Options:
     :concept      - a concept name or a collection of them; default all
     :axis         - an axis name or a collection of them, with or without
                     prefix: only the facts broken down along one of them
     :dimensions?  - false: only the values of the whole company (no axis);
                     true: only those with an axis; default both
     :text-blocks? - also the facts that hold a whole note or table
                     (concepts that end in TextBlock), as readable text under
                     :text; default false
   Example:
     (def f (e/filing \"AAPL\" :form \"10-K\"))
     (e/filing-facts f :concept \"RevenueFromContractWithCustomerExcludingAssessedTax\"
                       :axis \"StatementBusinessSegmentsAxis\")
     (e/filing-facts f :dimensions? false)"
  [filing-map & {:keys [concept axis dimensions? text-blocks?] :as opts}]
  (schema/validate! schema/FilingFactsArgs (assoc opts :filing-map filing-map))
  (instance/filing-facts filing-map :concept concept :axis axis :dimensions? dimensions?
                         :text-blocks? text-blocks?))

(defn tables
  "Extract HTML tables from a filing as a seq of tech.ml.dataset objects.

   Options:
     :n        — return only the nth table (0-indexed); returns a single dataset or nil
     :min-rows — only include tables with at least this many data rows (default 2;
                 :min-rows 1 also keeps single-row tables)
     :min-cols — only include tables with at least this many columns (default 2)

   Layout and navigation tables (no data row with at least two non-blank cells)
   and lists set as tables (a bullet or a note mark with its text) are
   filtered out.
   Column names come from the first substantive row, with sub-header rows
   (period dates, years, units) folded in; duplicates are suffixed _1, _2, etc.
   A header that the table repeats further down is left out there. A table
   that begins with its data (an amount in its first row, \"$1,507\") has no
   header: the columns are \"col_0\", \"col_1\", and the row is data.
   Colspan/rowspan grids are collapsed to one column per sub-column (all-blank
   columns dropped); \"$\"/\"%\"/\")\" cells are merged into their number.
   Numeric columns: commas, currency and % stripped, parentheses → negative,
   \"—\"/\"–\"/\"-\" → nil.
   A numeric column whose cells carry one agreed iXBRL tagging gets
   {:unit :scale} column metadata — (meta (ds/column d \"2026\")) =>
   {:unit \"USD\" :scale 6 …} means USD in millions (displayed value ×
   10^scale; \"pure\" :scale -2 is a percentage). A column that mixes units
   (an income statement with per-share rows) or an untagged (pre-iXBRL)
   filing carries none.

   Examples:
     (def f (e/filing \"AAPL\" :form \"10-K\"))

     ;; All data tables
     (e/tables f)

     ;; Only substantial tables
     (e/tables f :min-rows 5)

     ;; Specific table by index
     (e/tables f :n 0)
     (e/tables f :n 2)"
  [filing-map & {:keys [n min-rows min-cols] :or {min-rows 2 min-cols 2} :as opts}]
  (schema/validate! schema/TablesArgs (assoc opts :filing-map filing-map
                                             :min-rows min-rows :min-cols min-cols))
  (tables-ns/extract-tables filing-map :n n :min-rows min-rows :min-cols min-cols))

(defn save!
  "Download a filing's primary document to dir/<form>/<cik>/<accession>/
   (\"/\" in the form becomes \"_\", e.g. 10-K_A). Returns the saved file
   path, or nil when the filing has no primary document."
  [filing-map dir]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-save! filing-map dir))

(defn save-all!
  "Download all documents in a filing (including the complete submission
   text file) to the e/save! directory. Returns a seq of saved file paths."
  [filing-map dir]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-save-all! filing-map dir))

(defn filing-index
  "Return a filing's index: {:files [{:sequence :name :type :description :size} ...]
   :formType :filingDate :filers [{:name :role :cik} ...]}. :files lists every
   document in the filing (primary document, exhibits, XBRL, graphics)."
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-index filing-map))

(defn doc-url
  "Build the SEC archives URL for a specific document within a filing.
   doc-name is the filename as it appears in the filing index.

   Use (e/filing-index f) to see all available document names and types.

   Examples:
     ;; URL for a named exhibit
     (let [ex (e/exhibit f \"EX-21.1\")]
       (e/doc-url f (:name ex)))

     ;; URL for a known attachment
     (e/doc-url f \"R2.htm\")"
  [filing-map doc-name]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-doc-url filing-map doc-name))

(defn filing-document
  "Fetch a specific named document from a filing as a raw string.
   doc-name is the filename as it appears in the filing index.

   Use (e/exhibits f) or (e/filing-index f) to discover available document names.
   Use (e/doc-url f doc-name) if you only need the URL.

   Examples:
     ;; Fetch the subsidiaries exhibit content
     (def f  (e/filing \"AAPL\" :form \"10-K\"))
     (def ex (e/exhibit f \"EX-21.1\"))
     (e/filing-document f (:name ex))

     ;; Fetch a known attachment by name
     (e/filing-document f \"R2.htm\")"
  [filing-map doc-name]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-document filing-map doc-name))

(defn exhibits
  "Return all exhibit entries from a filing's index as a seq of maps.
   Each map has :name :type :description :sequence :size.
   Exhibits have :type values beginning with \"EX-\" (e.g. \"EX-21.1\", \"EX-31.1\").
   A pre-2001 filing is one file, the complete submission; its exhibits are
   named by their place in it (\"0000891618-98-001346.txt#4\"), which
   e/filing-document understands.

   Example:
     (def f (e/filing \"AAPL\" :form \"10-K\"))
     (e/exhibits f)
     ;=> ({:type \"EX-4.1\" :name \"a10-kexhibit4109272025.htm\" :description \"EX-4.1\" ...}
     ;    {:type \"EX-21.1\" :name \"a10-kexhibit21109272025.htm\" ...} ...)

   Fetch an exhibit's content:
     (e/filing-document f (:name (e/exhibit f \"EX-21.1\")))"
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-exhibits filing-map))

(defn exhibit
  "Return the first exhibit whose :type equals exhibit-type exactly, or nil.
   Most filings number their exhibits, so ask for \"EX-21.1\", not \"EX-21\"
   (list them with e/exhibits).

   Common exhibit types:
     \"EX-21\"   — subsidiaries list
     \"EX-23\"   — auditor consent
     \"EX-31.1\" — CEO Sarbanes-Oxley certification
     \"EX-31.2\" — CFO Sarbanes-Oxley certification
     \"EX-32\"   — Section 906 certifications

   To fetch the exhibit content, use (e/doc-url ...) to get the URL, or
   (e/filing-document ...) to fetch the raw content string directly:

     (def f  (e/filing \"AAPL\" :form \"10-K\"))
     (def ex (e/exhibit f \"EX-21.1\"))
     ;; Get the SEC URL:
     (e/doc-url f (:name ex))
     ;; Or fetch the content directly:
     (e/filing-document f (:name ex))"
  [filing-map exhibit-type]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-exhibit filing-map exhibit-type))

(defn xbrl-docs
  "Return all XBRL-related document entries from a filing's index as a seq of maps.
   Covers EX-101.* linkbases (schema, calculation, label, presentation,
   definition, and the instance in pre-inline filings) plus the instance SEC
   extracts from an inline-XBRL document (*_htm.xml, :type \"XML\").

   Example:
     (def f (e/filing \"AAPL\" :form \"10-K\"))
     (e/xbrl-docs f)
     ;=> ({:type \"EX-101.SCH\" :name \"aapl-20250927.xsd\" ...}
     ;    {:type \"EX-101.CAL\" :name \"aapl-20250927_cal.xml\" ...} ...
     ;    {:type \"XML\" :name \"aapl-20250927_htm.xml\" ...})"
  [filing-map]
  (schema/validate! schema/FilingMapArgs {:filing-map filing-map})
  (filing/filing-xbrl-docs filing-map))

;;; ---------------------------------------------------------------------------
;;; XBRL / company facts
;;; ---------------------------------------------------------------------------

(defn facts
  "Fetch XBRL company facts as a tech.ml.dataset.
   Options:
     :concept    - string or collection of strings to filter concepts
     :form       - \"10-K\" | \"10-Q\" (default: no filter)
     :start-date - \"YYYY-MM-DD\"; only periods that end on or after it
     :end-date   - \"YYYY-MM-DD\"; only periods that end on or before it
     :limit      - the first n rows (rows are sorted by :end, latest first)
   The dates are compared with :end, the last day of the period of a fact,
   not with the day it was filed.
   Example:
     (e/facts \"AAPL\")
     (e/facts \"AAPL\" :concept \"Assets\")
     (e/facts \"AAPL\" :concept [\"Assets\" \"NetIncomeLoss\"] :form \"10-K\")
     (e/facts \"AAPL\" :concept \"Assets\" :start-date \"2020-01-01\" :end-date \"2023-12-31\")"
  [ticker-or-cik & {:keys [concept form start-date end-date limit] :as opts}]
  (schema/validate! schema/FactsArgs (assoc opts :ticker-or-cik ticker-or-cik))
  (xbrl/get-facts-dataset (company/company-cik ticker-or-cik)
                          :concept concept
                          :form form
                          :start-date start-date
                          :end-date end-date
                          :limit limit))

(defn frame
  "Fetch cross-sectional data for a concept across all companies for a period.
   Returns a tech.ml.dataset sorted by :val descending, with columns
   :accn :cik :entityName :loc :end :val (plus :start for duration frames
   such as \"CY2023\"). :cik is a zero-padded 10-digit
   string (matching e/cik), so results join directly against other
   edgarjure output.
   Required:
     concept - GAAP concept string e.g. \"Assets\" \"NetIncomeLoss\"
     period  - frame string e.g. \"CY2023Q4I\" \"CY2023\"
   Options:
     :taxonomy - default \"us-gaap\"
     :unit     - default \"USD\"
   Example:
     (e/frame \"Assets\" \"CY2023Q4I\")
     (e/frame \"SharesOutstanding\" \"CY2023Q4I\" :unit \"shares\")"
  [concept period & {:keys [taxonomy unit] :or {taxonomy "us-gaap" unit "USD"} :as opts}]
  (schema/validate! schema/FrameArgs (assoc opts :concept concept :period period
                                            :taxonomy taxonomy :unit unit))
  (xbrl/get-concept-frame concept period :taxonomy taxonomy :unit unit))

;;; ---------------------------------------------------------------------------
;;; Financial statements
;;; ---------------------------------------------------------------------------

(defn concepts
  "Return a dataset of all XBRL concepts available for a company.
   Columns: :taxonomy :concept :label :description
   Each row is one distinct concept — use this to discover what data is available.
   Example: (e/concepts \"AAPL\")"
  [ticker-or-cik]
  (schema/validate! schema/CompanyArgs {:ticker-or-cik ticker-or-cik})
  (xbrl/get-concepts (company/company-cik ticker-or-cik)))

(defn income
  "Return income statement as a long-format tech.ml.dataset.
   \"Revenue\" is checked against the filing's other revenue tags, gross profit,
   cost and operating income, since some filers use the usual tag for a part of
   their revenue; it is missing if no tag can be right. This does not apply to
   :as-reported and to chains of your own.
   Foreign filers (Forms 20-F, 40-F and 6-K) get the same statements, in the
   currency they report in (:unit). Those that report under IFRS are read
   through chains of the IFRS taxonomy with the same labels, see
   (e/concepts-for :income :taxonomy \"ifrs-full\"); a company with years
   under both standards (Toyota) gets one statement over all of them.
   Options:
     :form     - \"10-K\" (default) or \"10-Q\", each with the facts of its
                 amendments (10-K/A, 10-Q/A) and of its transition reports
                 (10-KT, 10-QT, filed after a change of the fiscal year end).
                 For a foreign filer \"10-K\" reads the annual report on Form
                 20-F or 40-F and \"10-Q\" the interim reports on Form 6-K;
                 \"20-F\", \"40-F\" and \"6-K\" ask for the same
     :shape    - :long (default) or :wide
     :view     - :normalized (default) | :as-reported | :standardized
                 | :reclassified
                 :as-reported = raw rows, no dedup or label mapping
                 (:as-of still applies);
                 :standardized = normalized plus line items imputed from
                 arithmetic identities (rows carry :method :derived);
                 :reclassified = standardized plus line items reclassified to
                 one footing for all companies (\"Cost of Revenue (Reclassified)\",
                 \"SG&A (Reclassified)\", \"Operating Income (Reclassified)\", ...; rows
                 carry :method :reclassified and the :rule that made them)
                 - see (e/reclass-rules :income);
                 10-K values are the first-reported ones, not the latest
                 restatement
     :industry - :standard | :bank | :insurance | :reit. Auto-detected from the
                 company's SIC code when omitted (banks/insurers/REITs get
                 industry-specific concept chains). The :reclassified rules only
                 apply on :standard chains of companies that report under
                 US GAAP; for other industries and for IFRS filers
                 :view :reclassified equals :standardized with first-reported
                 10-K values
     :concepts - override the fallback chains with your own
                 [[label concept ...] ...] vectors (disables industry routing)
     :as-of    - ISO date string \"YYYY-MM-DD\" (default nil).
                 When set, only filings where :filed <= as-of-date are used
                 (point-in-time / look-ahead-safe mode).
   Long format carries :duration-months (not under :view :as-reported, whose
   rows are the raw companyfacts observations without the derived
   :line-item/:duration-months/:val-q/:val-ltm columns). 10-K queries keep the
   quarterly-footnote windows filed with the 10-K (3/6/9 months);
   :shape :wide keeps only the annual windows. 10-Q queries add :val-q
   (single quarter) and :val-ltm (trailing twelve months); share counts and
   per-share amounts are never differenced or summed (:val-q is the reported
   3-month value or nil, :val-ltm is nil)."
  [ticker-or-cik & {:keys [form shape as-of view industry concepts]
                    :or {form "10-K" shape :long} :as opts}]
  (schema/validate! schema/IncomeArgs (assoc opts :ticker-or-cik ticker-or-cik :form form :shape shape))
  (financials/income-statement ticker-or-cik :form form :shape shape :as-of as-of
                               :view view :industry industry
                               :concepts concepts))

(defn balance
  "Return balance sheet as a long-format tech.ml.dataset.
   Options:
     :form  - \"10-K\" (default) or \"10-Q\"; for a foreign filer these read
              Form 20-F or 40-F and Form 6-K (see e/income)
     :shape - :long (default) or :wide
     :view  - :normalized (default) | :as-reported | :standardized
              | :reclassified
              (:standardized imputes e.g. Total Liabilities, Total Equity
              = SE + NCI, and a derived-only \"Working Capital\" item;
              :reclassified adds items put together from the filer's parts:
              \"Retained Earnings incl. AOCI (Reclassified)\",
              \"Current Debt (Reclassified)\" and
              \"Long-Term Debt (Reclassified)\" incl. lease obligations,
              \"Redeemable Noncontrolling Interest (Reclassified)\",
              \"Nonredeemable Noncontrolling Interest (Reclassified)\" and
              \"Total Noncontrolling Interest (Reclassified)\",
              \"Preferred Stock (Reclassified)\",
              \"Stockholders Equity (Reclassified)\",
              \"Common Equity (Reclassified)\",
              \"Total Equity (Reclassified)\",
              \"Receivables (Reclassified)\" and
              \"Cash and Short-Term Investments (Reclassified)\")
     :concepts - override balance-sheet-concepts with your own
               [[label concept ...] ...] vectors
     :as-of - ISO date string \"YYYY-MM-DD\" (default nil).
               When set, only filings where :filed <= as-of-date are used
               (point-in-time / look-ahead-safe mode)."
  [ticker-or-cik & {:keys [form shape as-of view concepts]
                    :or {form "10-K" shape :long} :as opts}]
  (schema/validate! schema/StatementArgs (assoc opts :ticker-or-cik ticker-or-cik :form form :shape shape))
  (financials/balance-sheet ticker-or-cik :form form :shape shape :as-of as-of
                            :view view :concepts concepts))

(defn cashflow
  "Return cash flow statement as a long-format tech.ml.dataset.
   Options:
     :form  - \"10-K\" (default) or \"10-Q\"; for a foreign filer these read
              Form 20-F or 40-F and Form 6-K (see e/income)
     :shape - :long (default) or :wide
     :view  - :normalized (default) | :as-reported | :standardized
              | :reclassified
              (:standardized adds a derived \"Free Cash Flow\" line item and
              imputes \"D&A\" from separately tagged components; :reclassified
              has no cash flow rules and differs from :standardized only in
              keeping first-reported 10-K values)
     :concepts - override cash-flow-concepts with your own
               [[label concept ...] ...] vectors
     :as-of - ISO date string \"YYYY-MM-DD\" (default nil).
               When set, only filings where :filed <= as-of-date are used
               (point-in-time / look-ahead-safe mode; also for :as-reported).
   Long format carries :duration-months (not under :view :as-reported);
   10-K :shape :wide keeps only the
   annual windows. 10-Q queries add :val-q and :val-ltm (share counts and
   per-share amounts are never differenced or summed)."
  [ticker-or-cik & {:keys [form shape as-of view concepts]
                    :or {form "10-K" shape :long} :as opts}]
  (schema/validate! schema/StatementArgs (assoc opts :ticker-or-cik ticker-or-cik :form form :shape shape))
  (financials/cash-flow ticker-or-cik :form form :shape shape :as-of as-of
                        :view view :concepts concepts))

(defn financials
  "Return all three financial statements for a company.
   Returns {:income ds :balance ds :cashflow ds}
   Options:
     :form     - \"10-K\" (default) or \"10-Q\"; for a foreign filer these
                 read Form 20-F or 40-F and Form 6-K (see e/income)
     :shape    - :long (default) or :wide
     :view     - :normalized (default) | :as-reported | :standardized
                 | :reclassified (income + balance sheet reclassification;
                 first-reported 10-K values on all three statements)
     :industry - :standard | :bank | :insurance | :reit (income statement only)
     :as-of    - ISO date string \"YYYY-MM-DD\" (default nil).
                 All three statements use point-in-time deduplication
                 (every :view, including :as-reported)."
  [ticker-or-cik & {:keys [form shape as-of view industry]
                    :or {form "10-K" shape :long} :as opts}]
  (schema/validate! schema/FinancialsArgs (assoc opts :ticker-or-cik ticker-or-cik :form form :shape shape))
  (let [stmts (financials/get-financials ticker-or-cik :form form :shape shape :as-of as-of
                                         :view view :industry industry)]
    {:income (:income-statement stmts)
     :balance (:balance-sheet stmts)
     :cashflow (:cash-flow stmts)}))

(defn ratios
  "Return the financial ratios of a company per fiscal year, or per quarter
   over the last twelve months, as a long-format dataset: columns :end (end of
   the period), :ratio, :val, :numerator and :denominator, newest first.
   Ratios: Gross Margin, Operating Margin, EBITDA Margin, Net Margin, FCF
   Margin, Effective Tax Rate, ROE, ROA, Asset Turnover, Current Ratio, Quick
   Ratio, Debt to Equity, Debt to Assets, Net Debt to EBITDA, Interest
   Coverage. What each is made of: (e/ratio-definitions).
   The values are those first reported in the year's 10-K (:view :reclassified),
   so a ratio never uses a later restatement. Debt is long-term debt plus
   debt in current liabilities, lease liabilities included (\"Long-Term
   Debt (Reclassified)\" + \"Current Debt (Reclassified)\"); EBITDA is operating
   income plus depreciation and amortization. ROE, ROA and Asset Turnover
   divide by the average of the balances at the start and the end of the
   twelve months, so they start in the second year. A ratio is left out when one of its parts
   is missing or its denominator is zero or negative. Foreign filers (Forms
   20-F and 40-F, US GAAP or IFRS) get the same ratios.
   Options:
     :form     - \"10-K\" (default): one period per fiscal year; \"10-Q\": one
                 per quarter, income and cash flows summed over the last
                 twelve months. The fiscal year ends among them are the same
                 as with \"10-K\"; the quarters between come from the 10-Qs,
                 with the latest version of each value
     :shape    - :long (default) or :wide (one row per period, one column per
                 ratio)
     :as-of    - ISO date string \"YYYY-MM-DD\": only filings made on or
                 before that day are used
     :industry - :standard | :bank | :insurance | :reit, as for e/income
   Example:
     (e/ratios \"AAPL\" :shape :wide)
     (e/ratios \"AAPL\" :form \"10-Q\" :shape :wide)"
  [ticker-or-cik & {:keys [form shape as-of industry] :or {form "10-K" shape :long} :as opts}]
  (schema/validate! schema/RatiosArgs (assoc opts :ticker-or-cik ticker-or-cik :form form :shape shape))
  (ratios-ns/ratios ticker-or-cik :form form :shape shape :as-of as-of :industry industry))

(defn ratio-definitions
  "Return what e/ratios computes: {:ratios [{:ratio :numerator :denominator}
   ...] :derived [[label formula] ...] :averaged [label ...]}. Numerators and
   denominators are line items of the statements, or one of :derived (EBITDA,
   Debt, Net Debt, Quick Assets, each with its formula), or the \"Average
   ...\" of an :averaged balance sheet item."
  []
  {:ratios ratios-ns/definitions
   :derived ratios-ns/derived-items
   :averaged ratios-ns/averaged-items})

;;; ---------------------------------------------------------------------------
;;; Long-name aliases
;;;
;;; Every statement function also answers to its full name; e/search gets a
;;; companies-suffixed alias symmetric with e/search-filings. All functions
;;; taking keyword options also accept a single options map (Clojure 1.11+
;;; keyword-argument semantics): (e/income "AAPL" {:form "10-Q" :shape :wide})
;;; ---------------------------------------------------------------------------

(def ^{:doc "Long-name alias of e/income."
       :arglists '([ticker-or-cik & {:keys [form shape as-of view industry concepts]}])}
  income-statement income)

(def ^{:doc "Long-name alias of e/balance."
       :arglists '([ticker-or-cik & {:keys [form shape as-of view concepts]}])}
  balance-sheet balance)

(def ^{:doc "Long-name alias of e/cashflow."
       :arglists '([ticker-or-cik & {:keys [form shape as-of view concepts]}])}
  cash-flow cashflow)

(def ^{:doc "Alias of e/search — searches companies by name, symmetric with
  e/search-filings for full-text filing search."
       :arglists '([query & {:keys [limit]}])}
  search-companies search)

;;; ---------------------------------------------------------------------------
;;; Standardization introspection
;;; ---------------------------------------------------------------------------

(defn concepts-for
  "Return the active concept chains (and their EDN metadata) for a statement.
   statement: :income | :balance | :cash-flow
   Options:
     :industry - :standard (default) | :bank | :insurance | :reit (income only)
     :taxonomy - \"us-gaap\" (default) or \"ifrs-full\": the chains for
                 companies that report under IFRS (income chains for
                 :standard and :bank)
   Example: (e/concepts-for :income :industry :bank)
            (e/concepts-for :balance :taxonomy \"ifrs-full\")"
  [statement & {:keys [industry taxonomy] :or {industry :standard taxonomy "us-gaap"} :as opts}]
  (schema/validate! schema/ConceptsForArgs (or opts {}))
  (financials/concepts-for statement :industry industry :taxonomy taxonomy))

(defn reclass-rules
  "Return the reclassification ruleset used by :view :reclassified for a
   statement, as its full EDN map ({:ruleset :reclassified :rules [...] ...}),
   or nil when the statement has no rules (:income and :balance have rules;
   :cash-flow has none). A rule has an :id, the line item it makes (:target),
   a :formula, optional :guards and :notes that say what it does; statement
   rows carry the :id of their rule as :rule.
   Example:
     (e/reclass-rules :balance)
     (map (juxt :id :target) (:rules (e/reclass-rules :income)))"
  [statement]
  (reclass/ruleset-for statement))

(defn unmapped-concepts
  "Return the registry of us-gaap concepts seen in company facts that no
   active concept chain matched, accumulated across statement calls this
   session: {concept {:count n :first-seen date :example-ciks #{...}}}.
   :count is the number of distinct companies; concepts of every built-in
   chain (all statements and industries) and of custom :concepts count as
   mapped.
   Options:
     :top - only the n most frequent, as [concept info] pairs
   Grow chain coverage by reviewing this and extending the EDN concept files."
  [& {:keys [top] :as opts}]
  (schema/validate! schema/UnmappedConceptsArgs (or opts {}))
  (financials/unmapped-concepts :top top))

(defn clear-unmapped-concepts!
  "Reset the unmapped-concept registry."
  []
  (financials/clear-unmapped-concepts!))

(defn save-unmapped-concepts!
  "Write the unmapped-concept registry as EDN.
   Options:
     :path - output file (default ~/.edgarjure/unmapped-concepts.edn)
   Returns the path written."
  [& {:keys [path] :as opts}]
  (schema/validate! schema/SaveUnmappedArgs (or opts {}))
  (financials/save-unmapped-concepts! :path path))

;;; ---------------------------------------------------------------------------
;;; Panel datasets
;;; ---------------------------------------------------------------------------

(defn panel
  "Fetch XBRL facts for multiple companies and combine into a long-format dataset.
   Adds a :ticker column.
   Options:
     :concept - string or collection of strings (default all concepts)
     :form    - \"10-K\" (default) or \"10-Q\"; the facts of its amendments
                (10-K/A) and transition reports (10-KT) are included, and for
                a foreign filer those of Form 20-F or 40-F (\"10-K\") and of
                Form 6-K (\"10-Q\")
     :start-date, :end-date - \"YYYY-MM-DD\" strings; only periods that end
                on or after :start-date and on or before :end-date
     :as-of   - \"YYYY-MM-DD\" string; point-in-time filter — excludes filings submitted
                after this date and deduplicates per [ticker concept unit start end]
                keeping the most recently filed observation available at that date
   A company whose facts cannot be read (unknown ticker, no XBRL facts, HTTP
   error) is left out: a warning names it, and (:failed (meta panel)) lists
   {:ticker :type :status :message} for each.
   Example:
     (e/panel [\"AAPL\" \"MSFT\" \"GOOG\"] :concept [\"Assets\" \"NetIncomeLoss\"])
     (e/panel [\"AAPL\" \"MSFT\"] :concept \"Assets\" :as-of \"2022-01-01\")
     (e/panel [\"AAPL\" \"MSFT\"] :concept \"Assets\" :start-date \"2015-01-01\")"
  [tickers & {:keys [concept form start-date end-date as-of] :or {form "10-K"} :as opts}]
  (schema/validate! schema/PanelArgs (assoc opts :tickers tickers :form form))
  (dataset/multi-company-facts tickers :concept concept :form form
                               :start-date start-date :end-date end-date :as-of as-of))

(defn pivot
  "Pivot a long-format facts dataset to wide format.
   Rows = :end (per [:ticker :end] when the dataset has a :ticker column,
   e.g. e/panel output); columns = :concept; values = :val. One observation
   per [ticker end concept unit]: the longest duration window wins (fiscal
   year over quarterly-footnote rows), latest :filed among equal windows.
   Concepts reported in several units get one column per unit,
   \"<concept> (<unit>)\". Facts from 10-K filings whose window is 3, 6 or 9
   months (quarterly footnotes) are dropped first. Columns: :ticker (when
   present) and :end, then the concepts alphabetically. Returns a
   tech.ml.dataset."
  [ds]
  (dataset/pivot-wide ds))
