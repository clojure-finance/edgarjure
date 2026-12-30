# edgarjure

[![Clojars Project](https://img.shields.io/clojars/v/com.github.clojure-finance/edgarjure.svg)](https://clojars.org/com.github.clojure-finance/edgarjure)
[![CI](https://github.com/clojure-finance/edgarjure/actions/workflows/ci.yml/badge.svg)](https://github.com/clojure-finance/edgarjure/actions/workflows/ci.yml)
[![cljdoc](https://cljdoc.org/badge/com.github.clojure-finance/edgarjure)](https://cljdoc.org/d/com.github.clojure-finance/edgarjure)

**A Clojure library for SEC EDGAR — filings, financials, and XBRL data, ready for research.**

**[Website and guide](https://clojure-finance.github.io/edgarjure-website/)**: examples with their output, a worked study, and every function with its options.

Every public company in the U.S. files its financials, insider trades, institutional holdings, and risk disclosures with the SEC. That's decades of structured data covering thousands of firms — but getting at it programmatically means dealing with paginated APIs, inconsistent HTML, XBRL taxonomies, and rate limits. The Python ecosystem has several good libraries for different parts of this problem. edgarjure brings all of that functionality into a single Clojure stack built on `tech.ml.dataset`.

Pull a company's income statement in two lines. Screen an XBRL line item across every filer in a single call. Extract the full text of a 10-K's MD&A section. Download a decade of filings for a universe of tickers overnight. Financial statements are normalized — meaning the library maps the many different XBRL concept names companies use for the same line item (e.g., three different "Revenue" tags across accounting standard changes) to a single canonical label, and automatically picks the most recent filing when restatements exist. A point-in-time mode lets you see exactly the data that was available on any historical date, so your backtests and event studies are free of look-ahead bias. No API keys, no paid services — just SEC's public endpoints.

## What You Can Do

**Pull financial statements** — income statement, balance sheet, and cash flow, with automatic line-item resolution across different XBRL tags, restatement deduplication, and long or wide output. Four views per statement: as-reported, normalized (default), standardized — imputes missing line items from arithmetic identities (Gross Profit, Free Cash Flow, …) with full provenance — and reclassified, which adds line items on one footing for all companies on the income statement and balance sheet (cost of revenue without D&A, SG&A with R&D, debt with lease liabilities). Banks, insurers, and REITs automatically get industry-specific line items. Override the mappings for non-standard filers. For 10-Q data, quarterly and trailing-twelve-month values are derived automatically from YTD figures. Foreign companies that file Form 20-F or 40-F (TSMC, SAP, Toyota, Alibaba) get the same statements, whether they report under US GAAP or IFRS.

**Compute financial ratios** — margins, returns on equity and assets, liquidity, leverage and interest coverage per fiscal year, from the values each year's 10-K first reported, or per quarter over the last twelve months, with the numerator and denominator of every ratio beside it.

**Backtest without look-ahead bias** — the `:as-of` option on every financial statement and panel query restricts data to what was actually filed on or before a given date. Essential for event studies, strategy backtests, and panel regressions.

**Get XBRL financials as datasets** — company facts come as columnar datasets with human-readable labels. Discover available line items before querying. Build cross-sectional snapshots across all filers for a given period — useful for industry screens and peer comparisons.

**Read every tagged number of a filing** — revenue by segment, product and country, debt by instrument, the tags a company defines for itself, the cover page: all facts of one filing with the axes they are broken down along.

**Look up any public company** — by ticker or CIK, with structured metadata including SIC codes, fiscal year end, state of incorporation, and mailing addresses.

**Query filing history** — filter by form type or date range, list everything filed on a given day, or run a full-text search. Pagination is automatic, even for filers with 10,000+ filings. Amendments are handled transparently.

**Read filings** — as HTML, plain text, or structured data. Extract specific sections (MD&A, Risk Factors, any 10-K/10-Q/8-K item) with full section bodies. Parse HTML tables into datasets. Pull exhibits and XBRL linkbase documents.

**Parse insider trades and institutional holdings** — Forms 3, 4, 5 (beneficial ownership, including amendments), Schedules 13D/13G, and 13F-HR come back as structured maps and datasets, ready for ownership analysis.

**See what a mutual fund or ETF owns** — every position of its quarterly N-PORT portfolio, derivatives included, found by the fund's ticker.

**Read executive pay and private placements** — the Summary Compensation Table of a proxy statement and its pay-versus-performance table as datasets, and Form D notices (venture rounds, private funds) as maps.

**Download in bulk** — single company or batch, with bounded parallelism, skip-existing, and structured result envelopes reporting success, skip, or error per filing.

## Requirements

- Clojure 1.12+
- Java 21+

## Installation

```clojure
;; deps.edn
{:deps {com.github.clojure-finance/edgarjure {:mvn/version "0.5.17"}}}
```

## Getting Started

```clojure
(require '[edgar.api :as e])

;; SEC requires a User-Agent header — call once at startup
(e/init! "Your Name your@email.com")

;; Find a company
(e/cik "AAPL")              ;=> "0000320193"
(e/company-name "AAPL")     ;=> "Apple Inc."
(e/search "apple" :limit 5) ;=> [{:cik "0000320193" :name "Apple Inc." :tickers ["AAPL"]} ...]

;; Get the latest 10-K
(def f (e/filing "AAPL" :form "10-K"))

;; Read it
(e/text f)                   ;=> plain text string
(e/html f)                   ;=> raw HTML string

;; Extract the MD&A section (Item 7 in a 10-K)
(e/item f "7")
;=> {:title "Management's Discussion..." :text "...20k chars..." :method :html-heading-boundaries}

;; XBRL facts as a dataset
(e/facts "AAPL" :concept "Assets" :form "10-K")

;; Income statement with automatic line-item resolution and restatement dedup
(e/income "AAPL")
(e/income "AAPL" :shape :wide)   ; one row per fiscal year, one column per line item
```

Every function accepts a ticker or CIK interchangeably (a CIK may be a string or an integer). All arguments are keyword-based — no positional `form` or `type` parameters anywhere.

### Example: Apple's Net Income from the Last Three 10-Ks

```clojure
(require '[edgar.api :as e]
         '[tech.v3.dataset :as ds])

(e/init! "Your Name your@email.com")

;; Raw XBRL facts: every 10-K also reports the prior years, so a fiscal
;; year appears once per filing that contains it
(-> (e/facts "AAPL" :concept "NetIncomeLoss" :form "10-K")
    (ds/select-columns [:end :val :filed])
    (ds/head 4))
;=> | :end       | :val         | :filed     |
;   | 2025-09-27 | 112010000000 | 2025-10-31 |
;   | 2024-09-28 |  93736000000 | 2025-10-31 |
;   | 2024-09-28 |  93736000000 | 2024-11-01 |
;   | 2023-09-30 |  96995000000 | 2025-10-31 |

;; The normalized income statement resolves line items and deduplicates
;; restatements — one row per fiscal year
(-> (e/income "AAPL" :shape :wide)
    (ds/select-columns [:end "Net Income"])
    (ds/head 3))
;=> | :end       | Net Income   |
;   | 2025-09-27 | 112010000000 |
;   | 2024-09-28 |  93736000000 |
;   | 2023-09-30 |  96995000000 |
```

### Example: Gross Margin — Apple vs. Peers

`e/frame` pulls a single XBRL line item for **every SEC filer** in a given fiscal year — in one API call. Frames return raw tags, so pick the tag most filers use (`e/unmapped-concepts` and `e/concepts` help discover coverage):

```clojure
;; Pull FY2023 revenue and gross profit for ALL filers — just two API calls
(def revenue  (e/frame "RevenueFromContractWithCustomerExcludingAssessedTax" "CY2023"))
(def gross-pr (e/frame "GrossProfit" "CY2023"))

;; Filter to a peer group — :cik is a zero-padded string, same as (e/cik ...)
(def peers #{"0000320193" "0000789019"})   ; AAPL, MSFT

(def rev-peers (-> (ds/filter-column revenue :cik peers)
                   (ds/select-columns [:cik :entityName :val])
                   (ds/rename-columns {:entityName :company :val "Revenue"})))
(def gp-peers  (-> (ds/filter-column gross-pr :cik peers)
                   (ds/select-columns [:cik :val])
                   (ds/rename-columns {:val "Gross Profit"})))

;; Join and compute gross margin
(require '[tech.v3.dataset.join :as j])
(def result
  (-> (j/inner-join :cik rev-peers gp-peers)
      (ds/column-map :gross-margin (fn [gp rev] (when (pos? rev) (double (/ gp rev))))
                     ["Gross Profit" "Revenue"])
      (ds/sort-by-column :gross-margin >)
      (ds/select-columns [:company "Revenue" "Gross Profit" :gross-margin])))

result
;=> | :company              | Revenue      | Gross Profit | :gross-margin |
;   | MICROSOFT CORPORATION | 211915000000 | 146052000000 | 0.689         |
;   | Apple Inc.            | 383285000000 | 169148000000 | 0.441         |
```

The `revenue` and `gross-pr` datasets already contain every filer — to screen
the full universe (e.g., by SIC code) just change the filter. Caveats: not
every company files every tag (Alphabet, for example, does not tag
`GrossProfit`, so it drops out of this join — `(e/income "GOOG" :view
:standardized)` derives it instead), and looking up SIC codes via
`e/company-metadata` requires one API call per company, so filtering thousands
of filers that way may take a few minutes at the SEC's 10 requests/second
rate limit.

### Guided Tour Notebook

`examples/notebook.clj` is a [Clerk](https://github.com/nextjournal/clerk) notebook touring the whole library — statements and views, industry routing, quarterly/LTM derivation, point-in-time mode, panels, and ownership forms:

```
clj -M:clerk:nrepl
;; in the REPL:
(require '[nextjournal.clerk :as clerk])
(clerk/serve! {:browse? true})
(clerk/show! "examples/notebook.clj")
```

## The `edgar.api` Namespace

`edgar.api` is the recommended entry point. Require it as `[edgar.api :as e]` and you have access to everything. Its functions validate their arguments with Malli at entry — bad inputs throw informative `ex-info` errors, and so does an unknown option (`:asof` → "should be spelled :as-of").

### Company Lookup

```clojure
(e/cik "AAPL")                ;=> "0000320193"
(e/cik "BRK.B")               ;=> "0001067983" (share-class dots accepted)
(e/cik 320193)                ;=> "0000320193" (integer CIKs accepted)
(e/ticker 1652044)            ;=> "GOOGL" (reverse lookup; primary share class, nil if unlisted)
(e/company-name "AAPL")       ;=> "Apple Inc."
(e/company "AAPL")            ; full SEC submissions map

;; Search entities by CURRENT name (ticker and CIK queries match too), best match first
(e/search "apple" :limit 5)
;=> [{:cik "0000320193" :name "Apple Inc." :tickers ["AAPL"]} ...]   ; at most 10 results

(e/company-metadata "AAPL")
;=> {:cik "0000320193" :name "Apple Inc." :sic "3571"
;    :sic-description "Electronic Computers" :state-of-inc "CA"
;    :fiscal-year-end "0926" :tickers ["AAPL"]
;    :addresses {:business {:street1 "ONE APPLE PARK WAY" :city "CUPERTINO" ...} ...}
;    :former-names [{:name "APPLE INC" :from "2007-01-10" :to "2019-08-05"} ...]
;    ...}
```

### Filings

```clojure
;; Query filing history — amendments excluded by default
(e/filings "AAPL" :form "10-K" :limit 5)
(e/filings "AAPL" :form "10-K" :include-amends? true)   ; 10-K and 10-K/A
(e/filings "AAPL" :form "10-K/A")                       ; amendments only
;; Keys are EDGAR's own camelCase field names (:filingDate :reportDate
;; :accessionNumber :primaryDocument :isInlineXBRL …), not kebab-case

;; Get a specific filing
(e/filing "AAPL" :form "10-K")          ; latest
(e/filing "AAPL" :form "10-K" :n 2)    ; 3rd latest (0-indexed)
(e/latest-effective-filing "AAPL" :form "10-K")  ; prefers amendment if newer

;; Look up by accession number — essential for reproducibility
(def f (e/filing-by-accession "0000320193-23-000106"))
;=> {:cik "0000320193" :accessionNumber "0000320193-23-000106" :form "10-K"
;    :primaryDocument "..." :filingDate "2023-11-03" :url "..."
;    :filers [{:name "Apple Inc." :role "Filer" :cik "0000320193"}]}
;; :cik is the company the filing is about, even when a filing agent submitted it;
;; :filers lists every entity on the filing index (e.g. issuer and owner of a Form 4)

;; The filing's index: every document, plus form type, filing date, and filers
(e/filing-index f)
;=> {:files [{:sequence "1" :name "..." :type "10-K" :description "..." :size "..."} ...]
;    :formType "10-K" :filingDate "2023-11-03" :filers [...]}

;; Daily index — every filing disseminated on a given date, one map per filing
(e/daily-filings "2026-03-10")
(e/daily-filings "2026-03-10" :form "8-K")   ; exact match: excludes 8-K/A
;=> ({:accessionNumber "..." :form "8-K" :filingDate "2026-03-10"
;     :cik "..." :companyName "..." :filers [{:cik "..." :name "..."}]} ...)

;; :cik is the FIRST listed filer (for a Form 4 often the owner) — match on :filers
(e/daily-filings "2026-03-10" :form "4"
                 :filter-fn (fn [f] (some #(= "0000320193" (:cik %)) (:filers f))))

;; Quarterly full index (1993 onward) — every filing in a quarter
(e/quarterly-index 2025 4 :form "10-K")      ; :form is exact
;=> ({:cik "0001000230" :company-name "OPTICAL CABLE CORP" :form-type "10-K"
;     :date-filed "2025-12-18" :filename "edgar/data/1000230/0001437749-25-038228.txt"} ...)

;; Full-text search via SEC EFTS (filings since 2001) — one map per filing
(e/search-filings "climate risk" :forms ["10-K"] :start-date "2022-01-01")
;=> ({:accessionNumber "..." :cik "..." :form "10-K" :filingDate "..." :companyName "..."
;     :document "..." :url "..." ...raw EFTS fields (:items :period_ending :sics ...)} ...)

;; As a dataset
(e/filings-dataset "AAPL" :form "10-K")

;; Mutual funds and ETFs: by ticker, series id or class id
(e/fund "VOO")
;=> {:cik "0000036405" :series-id "S000002839" :class-id "C000092055" :ticker "VOO"
;    :classes [{:class-id "C000007773" :ticker "VFINX"} ...]}
(e/fund-filings "VOO" :form "NPORT-P" :limit 4)   ; only this fund's filings
```

A fund is a series of a trust, and only the trust has a CIK: `(e/filings "0000036405" ...)` mixes the filings of all Vanguard index funds, so use `e/fund-filings` for one of them. A few ETFs are unit trusts with a CIK and ticker of their own (SPY, DIA); `e/filings` finds those.

Every map these functions return works directly with `e/html`, `e/text`, `e/items`, `e/obj`, and the exhibit API below. The daily index is the SEC's daily master index: it is complete, but it carries neither the primary document nor 8-K item numbers — call `e/filing-by-accession` for the former, and use `e/search-filings` (whose hits carry `:items`) to filter 8-Ks by item. It is empty for weekends, holidays, future dates, and the current day until the SEC publishes the index around 10 pm ET; it throws when the SEC refuses access (e.g. a missing User-Agent). `e/quarterly-index` reads the quarter's `master.idx` (30–60 MB; not held in the in-memory cache). For `e/search-filings`, a single `:start-date` or `:end-date` works (the other bound defaults to today or 2001-01-01), and `:forms` also matches amendments (`["8-K"]` returns 8-K/A too). EFTS caps search results at 10,000 offsets — narrow the query or date range for exhaustive sweeps.

### Filing Content and Section Extraction

10-K and 10-Q filings are divided into numbered item sections (e.g., Item 7 = MD&A, Item 1A = Risk Factors), 8-Ks into numbered event items (e.g., Item 2.02 = Results of Operations). edgarjure extracts the full text of any section — not just the heading, but the entire body.

```clojure
(def f (e/filing "AAPL" :form "10-K"))

;; Raw content
(e/html f)                        ; full HTML of the primary document
(e/text f)                        ; plain text: a blank line between paragraphs, a line per table row (plain-text filings: their own lines); without running page headers

;; Extract individual sections by item number
;; Item 7 = "Management's Discussion and Analysis" (MD&A)
(e/item f "7")
;=> {:title "Management's Discussion..." :text "...20k chars..." :method :html-heading-boundaries}

;; Extract multiple sections at once
;; Item 7 = MD&A, Item 1A = Risk Factors; :remove-tables? leaves tables out of the text
;; (but not the sentences in them: some filings set whole pages as tables)
;; (a combined heading such as "Items 1 and 2. Business and Properties" is returned as "1")
(e/items f :only #{"7" "1A"} :remove-tables? true)
;=> {"7"  {:title "Management's Discussion..." :text "..." :method ...}
;    "1A" {:title "Risk Factors" :text "..." :method ...}}

;; 10-Q filings use a two-part numbering scheme with Roman numerals:
;; Part I (financial) and Part II (other disclosures), e.g.:
;; "I-1" = Financial Statements, "I-2" = MD&A, "II-1A" = Risk Factors
(def q (e/filing "AAPL" :form "10-Q"))
(e/items q :only #{"I-2" "II-1A"})   ; MD&A and Risk Factors from a 10-Q

;; 8-K items use the SEC's decimal numbering (1.01 ... 9.01)
(e/items (e/filing "AAPL" :form "8-K"))
;=> e.g. {"2.02" {:title "..." :text "..." ...} "9.01" {...}}

;; Some filings (Intel, GE, Citigroup, other banks) have no item headings, only an index of the pages
;; of each item. Their items have the text of those pages, and say so:
;=> {"7" {:title "Management's Discussion..." :text "..." :method :cross-reference-index
;         :pages "18-49" :index-entry "18-49"}}

;; The text of an item can be elsewhere: :refers-to is :annual-report, :proxy, :exhibit or, in another
;; place of the filing itself ("See page F-1"), :same-document, and :text is only the reference
;; ("incorporated by reference to pages 18 through 22 of the 1997 Annual Report")
(remove (comp :refers-to val) (e/items f))   ; without them

;; About one 10-K in a hundred numbers its items in its own way (those of the old Form 10-KSB, or one less
;; after an item left out). They have their usual ids, and :original-id is the number in the filing:
;=> {"7" {:title "Management's Discussion..." :text "..." :original-id "6"}}

;; A 10-K in an order of its own (Honeywell, Morgan Stanley) names its sections in a table of
;; contents with links. An item that no heading gives is the section its link leads to:
(e/item (e/filing "HON" :form "10-K") "1A")
;=> {:title "Risk Factors" :text "Our business, operating results, ..." :method :contents-links}

;; Take the MD&A from the annual report in exhibit 13 (IBM, U.S. Bancorp, Wells Fargo; common in the 1990s)
(e/item (e/filing "IBM" :form "10-K") "7" :exhibit-13? true)
;=> {:title "..." :text "..." :method :exhibit-13 :exhibit "EX-13" :reference "..."}
;   when it is not found there: the reference, with :refers-to
;; An MD&A at the end of the filing itself (an appendix, pages F-1 to F-9) is always taken from there:
;; :method :same-document, with the :reference

;; Batch extraction across many filings — saves results to disk as EDN
(require '[edgar.extract :as extract])
(extract/batch-extract! (e/filings "AAPL" :form "10-K" :limit 10)
                        "/data/extracted"
                        :items #{"7" "1A"}
                        :remove-tables? true
                        :skip-existing? true)

;; HTML tables → seq of tech.ml.dataset (with numeric type inference)
(e/tables f)
(e/tables f :min-rows 5 :min-cols 3)   ; filter small tables (:min-rows 1 keeps single-row tables)
(e/tables f :n 0)                      ; first table only

;; Exhibits and XBRL linkbase documents
(e/exhibits f)              ; seq of exhibit maps {:name :type :description :sequence :size}
(e/exhibit f "EX-21.1")     ; subsidiaries exhibit, or nil — :type must match exactly
(e/xbrl-docs f)             ; XBRL instance, schema, and linkbase files

;; Fetch exhibit content — two equivalent patterns:
(def ex (e/exhibit f "EX-21.1"))
(e/filing-document f (:name ex))   ; raw content string
(e/doc-url f (:name ex))           ; SEC archives URL

;; Structured parse via form-specific parser (e.g., Form 4 → insider trade map)
(e/obj f)

;; Save filing to disk under dir/<form>/<cik>/<accession>/ ("10-K/A" → "10-K_A")
(e/save! f "/data/filings")      ; primary document only
(e/save-all! f "/data/filings")  ; all attachments
```

`e/tables` skips layout tables and turns each data table into a dataset: column names come from the header row with sub-header rows folded in (period dates, years, units — e.g. `"Three Months Ended September 30, 2026"` or `"2025 Amount (in millions)"`), colspan grids collapse to one column per sub-column (a header spanning two years, or an amount + "% of revenues" pair per year, splits into one column each), `$`/`%`/`)` fragment cells merge into their number, parentheses become negatives, and `—`/`-` placeholders read as nil so the column stays numeric. A header that the table repeats further down, for a second period or on the next page, is left out there, and a note in the first column of the header's last line (`(Dollars in thousands)`) is the name of that column. A line above the header with one cell over several columns (`Year Ended December 31,`) is put before their names. A table that begins with its data, as many roll-forwards and tables of maturities do, has no header: when its first row has an amount (`$1,507`, not a year), the row is data and the columns are `col_0`, `col_1`. Lists set as tables (bullets or note marks with their texts), the check boxes of the cover page and blocks of signatures are skipped like layout tables. On iXBRL filings (roughly 2019 onward) the filer's own tagging also lands in column metadata: a numeric column whose cells all carry the same unit and scale gets `{:unit :scale}` — `(meta (ds/column d "Three Months Ended September 30, 2026"))` ⇒ `{:unit "USD" :scale 6 …}` means USD in millions (the displayed value × 10^scale; `"pure"` with `:scale -2` is a percentage, `"shares"` with `:scale 6` share counts in millions). Units spell like `e/facts` units (`"USD"`, `"shares"`, `"USD/shares"`); a column that mixes units — an income statement whose columns hold both totals and per-share lines — carries none rather than a wrong one. Most filings number their exhibits, so `e/exhibit` wants the full type (`"EX-21.1"`, not `"EX-21"`) — list them with `e/exhibits`.

Pre-2001 plain-text filings are parsed line by line (item headings such as `ITEM 7. MANAGEMENT'S DISCUSSION ...`), with the same `:only` filtering; when the index lists only the complete submission text file, its first document serves as the primary document, and `e/exhibits` lists the others (`"0000891618-98-001346.txt#4"`). Older variants (10-K405, 10-KT, 10-KSB, 10-QSB, 10-QT) and amendments use the item list of their base form (10-KSB: MD&A is Item 6). `:remove-tables?` leaves out their `<TABLE>` blocks. The text keeps the lines of the filing, without its SGML tags (`<PAGE>`, `<TABLE>`, `<S>`, `<C>`); the page number next to a `<PAGE>` goes with it, a paragraph that runs over a page is in one piece, and a page header that stood within it is left out, or follows it when it is none that the filing repeats. A 10-K that has no heading for Item 1, only `PART I`, has the item from there to Item 1A, with a blank title unless the filing writes "Business" there. A 10-K whose headings are the titles alone (`BUSINESS`, `RISK FACTORS`), and a filing that names the item behind the title (`Risk Factors (Item 1A)`), are read by those headings when there are no others. An item that only a table of contents names is its entry there and no more, and is left out when nothing stands behind the title. In a 10-Q that has `PART I` only in its table of contents, the items of Part I are told from those of Part II by their titles. Known limitations: filings with headings in words of their own give no items or only the entries of their index; the page numbers of HTML filings stay in the text. `e/items` and `e/text` leave out the page headers and footers that a filing repeats at its page breaks (the name of the company, `PART II`, `NOTES TO CONSOLIDATED FINANCIAL STATEMENTS (CONTINUED)`) and its links to the table of contents; a page break is a page number, such a link, a page break of the HTML or a `<PAGE>` line. A header in a filing without page breaks stays, and so does one that stands on fewer than four pages or one page in ten.

### XBRL Facts and Concept Discovery

```clojure
;; Full facts dataset (~24k rows for AAPL) — columns: :taxonomy :concept :label
;;   :description :unit :start (duration facts) :end :val :accn :fy :fp :form :filed :frame
(e/facts "AAPL")
(e/facts "AAPL" :concept "Assets")
(e/facts "AAPL" :concept ["Assets" "NetIncomeLoss"] :form "10-K")
;; Only periods that end within a range of dates; :limit keeps the first n rows (latest first)
(e/facts "AAPL" :concept "Assets" :start-date "2020-01-01" :end-date "2023-12-31")
(e/facts "AAPL" :concept "Assets" :form "10-K" :limit 5)
;; :unit is the full XBRL unit: "USD", "shares", per-share facts "USD/shares"

;; Discover what concepts are available
(e/concepts "AAPL")   ;=> dataset [:taxonomy :concept :label :description]

;; Cross-sectional: one concept across all filers for a period
(e/frame "Assets" "CY2023Q4I")
(e/frame "SharesOutstanding" "CY2023Q4I" :unit "shares")
```

### The Facts of One Filing: Segments and Company Tags

`e/facts` has one value per concept and period, and only for the standard tags. A filing says more: the same concept broken down along an axis (revenue by segment, product or country, debt by instrument), the tags a company defines for itself, and the data of its cover page. `e/filing-facts` reads all of it from the filing's XBRL instance document:

```clojure
(def f (e/filing "AAPL" :form "10-K"))

(e/filing-facts f)                          ; every fact: 1,073 rows for this 10-K
(e/filing-facts f :dimensions? false)       ; only the values of the whole company
(e/filing-facts f :concept "RevenueFromContractWithCustomerExcludingAssessedTax"
                  :axis "ProductOrServiceAxis")
;=> | :taxonomy | :concept                     | :dimensions                                  | :unit | :start     | :end       | :val         | :decimals |
;   | us-gaap   | RevenueFromContractWith...   | {"srt:ProductOrServiceAxis" "aapl:IPhoneMember"} | USD   | 2025-09-28 | 2026-09-26 | 254098000000 | -6        |
;   | us-gaap   | RevenueFromContractWith...   | {"srt:ProductOrServiceAxis" "aapl:MacMember"}    | USD   | 2025-09-28 | 2026-09-26 | 37929000000  | -6        | ...

(e/filing-facts f :concept "OperatingIncomeLoss" :axis "StatementBusinessSegmentsAxis")  ; by segment
(e/filing-facts (e/filing "TSM" :form "20-F") :concept "Revenue" :axis "MajorCustomersAxis")
```

Columns: `:taxonomy` (the prefix of the concept: `"us-gaap"`, `"ifrs-full"`, `"dei"` for the cover page, or the company's own such as `"aapl"`), `:concept`, `:dimensions` (a map from axis to member, with the names of the filing; `{}` for a value of the whole company), `:unit` (as in `e/facts`), `:start` and `:end`, `:val` for numbers, `:text` for other facts, and `:decimals` (how exact the value is: `-6` means rounded to millions). The facts come in the order of the filing, with the comparative figures of earlier periods among them.

- `:concept` and `:axis` take one name or several; an axis may be given with or without its prefix.
- `:text-blocks? true` adds the notes and tables that are tagged as a whole (concepts that end in `TextBlock`), as readable text under `:text`.
- It works for every filing with XBRL: 10-K and 10-Q since 2009 to 2011, 20-F and 40-F, 8-K cover pages, proxy statements since 2023. A filing without XBRL gives an empty dataset.
- A filing states many figures more than once; each is one row here, the most exact one.

Checked against `e/facts` on 48 annual and quarterly reports of 14 companies from 2011 to 2026: of the 29,795 values the company-facts endpoint has for these filings, 29,708 are here with the same number. Of the others, 78 are values a filing states for a single day, which the endpoint gives as a point in time and the filing as a period that starts and ends that day, and 9 are par values of a few millionths of a dollar that the endpoint rounds.

### Financial Statements

Income statement, balance sheet, and cash flow — with automatic line-item resolution, restatement deduplication, and duration/instant filtering built in.

```clojure
(e/income   "AAPL")                    ; long format (default)
(e/income   "AAPL" :shape :wide)       ; one row per fiscal year, one column per line item
(e/balance  "AAPL" :form "10-Q")
(e/cashflow "AAPL")

;; All three at once
(e/financials "AAPL")
;=> {:income ds :balance ds :cashflow ds}
(e/financials "AAPL" :shape :wide)

;; Quarterly and LTM (10-Q income/cashflow only)
(e/income   "AAPL" :form "10-Q")        ; adds :duration-months :val-q :val-ltm
(e/cashflow "AAPL" :form "10-Q")        ; single-quarter + trailing 12 months
```

A 10-K also carries quarterly-footnote figures (e.g. fourth-quarter data sharing the fiscal-year end date). Long-format 10-K income and cash-flow output keeps those rows and tags every row with `:duration-months` (3/6/9/12) — select `(= 12 :duration-months)` for the annual figures. `:shape :wide` keeps only the annual windows. Wide output never mixes units in one cell: a line item reported in two units gets a column for each. The unit with the most values in the statement, the currency the company reports in, keeps the plain name and the other is `"<line item> (<unit>)"`.

### Financial Ratios

```clojure
(e/ratios "AAPL" :shape :wide)
;=> |       :end | Gross Margin | Operating Margin | EBITDA Margin | Net Margin | ... |  ROE |  ROA | ... | Debt to Equity | ...
;   | 2025-09-27 |        0.469 |            0.320 |         0.348 |      0.269 | ... | 1.71 | 0.31 | ... |           1.52 | ...

(e/ratios "AAPL" :form "10-Q" :shape :wide)   ; one row per quarter, over the last twelve months
(e/ratios "AAPL")                       ; long: :end :ratio :val :numerator :denominator
(e/ratios "AAPL" :as-of "2020-01-01")   ; only what was filed by then
(e/ratio-definitions)                   ; what each ratio is made of
```

Fifteen ratios per fiscal year: Gross, Operating, EBITDA, Net and FCF Margin, Effective Tax Rate, ROE, ROA, Asset Turnover, Current and Quick Ratio, Debt to Equity, Debt to Assets, Net Debt to EBITDA and Interest Coverage. The long format has the two values each ratio was computed from, so that it can be checked against the filing.

The values are those of `:view :reclassified`: what the year's own 10-K reported, never a later restatement, so the ratio of a year is what a reader of that 10-K could compute. Debt is long-term debt plus debt in current liabilities, lease liabilities included (`"Long-Term Debt (Reclassified)"` + `"Current Debt (Reclassified)"`); EBITDA is operating income plus depreciation and amortization. ROE, ROA and Asset Turnover divide by the average of the opening and the closing balance, so they start in a company's second year. A ratio is left out when one of its parts is missing or its denominator is zero or negative: a return on negative equity says nothing. A fiscal year of other than twelve months (a transition period) has no ratios.

With `:form "10-Q"` there is a period for every quarter end: income and cash flows are the sums of the last four quarters, balances those of the quarter end, averages those of the quarter end and the one a year before. The fiscal year ends among them have the same ratios as without the option. The quarters between come from the 10-Qs, each value in its latest version; `:as-of` gives what was known on a day.

### Quarterly and LTM Derivation

For 10-Q queries on income statement and cash flow (flow variables), the long-format output includes three derived columns: `:duration-months` classifies each observation window (3/6/9/12 months, tolerant of 52/53-week fiscal calendars), `:val-q` is the single-quarter value, and `:val-ltm` is the trailing twelve months. Derivation works purely from each observation's actual `:start`/`:end` dates — deliberately not from SEC's `:fy`/`:fp` fields, which describe the filing rather than the observation and collide across the comparative periods a 10-Q contains. Quarters come from same-fiscal-year-start YTD differencing; 10-K annual rows participate so that fiscal Q4 (never filed as a 10-Q) is derived as FY − 9M YTD, which is what makes LTM windows computable. Share counts and per-share amounts are never differenced or summed: their `:val-q` is the reported 3-month value (nil when only YTD is reported) and `:val-ltm` is nil. Balance sheet queries are unaffected.

### Point-in-Time Data

> **Essential for backtesting and investment strategy research.**

By default, financial statements return the latest restated values — suitable for current analysis but biased for historical backtests. The `:as-of` option restricts to filings submitted on or before a given date, giving you exactly what a market participant knew at that point. It applies to every view, `:as-reported` included. Restatements count from the day they are filed, also in an amendment: `:form "10-K"` reads 10-K/As too, and `"10-Q"` 10-Q/As (except annual statements under `:view :reclassified`, which keep the first-reported values). The reports on a transition period, which a company files after changing the end of its fiscal year, are read in the same way: a 10-KT with `:form "10-K"`, a 10-QT with `"10-Q"`.

```clojure
;; Current (default): latest restated figures
(e/income "AAPL")

;; Point-in-time: only data available in EDGAR as of 2022-01-01
(e/income "AAPL" :as-of "2022-01-01")

;; Consistent vintage across all three statements
(e/financials "AAPL" :as-of "2022-01-01")

;; Panel — point-in-time across multiple tickers
(e/panel ["AAPL" "MSFT" "GOOG"] :concept "Assets" :as-of "2022-01-01")

;; Combinable with other options
(e/income "AAPL" :as-of "2022-01-01" :shape :wide :form "10-Q")
```

**Caveats:** Accounting standard changes (e.g., ASC 606) restate prior periods within the same filing — restrict your panel or model the structural break. Raw `e/facts` datasets are unfiltered; filter on `:filed` manually if needed. The `:filed` date is the SEC submission date, not the earnings announcement — add a few days buffer for tight event windows.

### Four Views: As-Reported, Normalized, Standardized, Reclassified

Every statement function takes a `:view` option exposing four layers of the same underlying XBRL facts:

```clojure
(e/income "AAPL" :view :as-reported)   ; raw rows exactly as filed — no dedup, no mapping
(e/income "AAPL")                      ; :normalized (default) — canonical labels + restatement dedup
(e/income "AAPL" :view :standardized)  ; + missing line items imputed from arithmetic identities
(e/income "AAPL" :view :reclassified)  ; + line items on one footing for all companies
```

The standardized view fills gaps commercial databases fill by hand: if a filer doesn't tag `GrossProfit`, it is derived as Revenue − Cost of Revenue; Total Liabilities from L&E − Equity; a `"Free Cash Flow"` line item (OCF − Capex) is added to the cash flow statement. Derived rows are fully auditable — they carry `:method :derived` and `:derived-from [operand labels]`, while reported rows carry `:method :direct`.

Filers do not always use the same tag for total revenue: some have only a part of it, or a zero, under the usual one. In every view but `:as-reported`, `"Revenue"` is therefore checked against the filer's other revenue tags, gross profit, cost and operating income. When no tag can be right, the row is missing in the normalized view, and the standardized view derives it if it can.

The reclassified view goes one step further. Companies draw the lines of their statements differently: one has depreciation inside its cost of sales, another shows it separately; one has R&D within SG&A, another beside it. A rule engine (`edgar.reclass`, rules in `resources/edgar/reclass/`) adds line items that put them on one footing, alongside the originals.

| Income statement | What it is |
|---|---|
| `"Cost of Revenue (Reclassified)"` | without D&A (taken from the cash flow statement) |
| `"SG&A (Reclassified)"` | with R&D, and put together from its components for filers that tag selling and administrative expense separately |
| `"R&D Expense (Reclassified)"` | the reported R&D line; built from an extension tag, such as AMZN's technology and content, it needs FSDS (see below) |
| `"D&A (Reclassified)"` | depreciation plus amortization of intangibles |
| `"Operating Costs before D&A (Reclassified)"` | cost of revenue plus SG&A, or the filer's total of costs and expenses without D&A and special items |
| `"Special Items (Reclassified)"` | restructuring, impairment, litigation and similar charges, as a negative number |
| `"Operating Income (Reclassified)"` | with those charges added back, without gains on asset sales |
| `"Operating Income before D&A (Reclassified)"` | the same plus D&A |
| `"Revenue (Reclassified)"` | net of excise taxes where the filer tags them, and the sales line rather than a revenue total that includes other income |
| `"Gross Profit (Reclassified)"` | that revenue less the reclassified cost of revenue |

| Balance sheet | What it is |
|---|---|
| `"Current Debt (Reclassified)"`, `"Long-Term Debt (Reclassified)"` | with finance-lease and operating-lease liabilities; for a company without a debt line of the usual tags, the sum of its convertible debt, credit lines, notes and lease liabilities |
| `"Receivables (Reclassified)"` | trade receivables with non-trade ones, tax refunds, contract assets and receivables from related parties |
| `"Cash and Short-Term Investments (Reclassified)"` | cash plus short-term investments |
| `"Retained Earnings incl. AOCI (Reclassified)"` | retained earnings plus accumulated other comprehensive income |
| `"Preferred Stock (Reclassified)"` | with redeemable preferred stock that stands outside equity |
| `"Stockholders Equity (Reclassified)"`, `"Common Equity (Reclassified)"`, `"Total Equity (Reclassified)"` | parent equity plus that redeemable preferred stock; the same without preferred stock; the same with noncontrolling interest |
| `"Redeemable Noncontrolling Interest (Reclassified)"`, `"Nonredeemable Noncontrolling Interest (Reclassified)"`, `"Total Noncontrolling Interest (Reclassified)"` | outside equity, within equity, and both |

Some rules are for certain presentations: filers with no cost-of-sales line (operating costs from the filer's total of costs and expenses or from operating income, cost of revenue as what is left of them after SG&A), filers that tag their cost of sales as excluding depreciation (taken as tagged) and integrated oil companies (exploration expense in SG&A; operating expenses and non-income taxes in cost of revenue). On 10-K statements the view keeps each value as *first reported* by the fiscal year's own 10-K rather than the latest restatement.

Reclassified rows carry `:method :reclassified`, the `:rule` that produced them and `:derived-from`; inspect the rules, each with a note on what it does, with `(e/reclass-rules :income)` or `(e/reclass-rules :balance)`. The income rules only apply to the standard (industrial) chains: for companies routed to bank, insurance, or REIT chains, `:view :reclassified` on the income statement equals `:view :standardized` with first-reported 10-K values. The items are approximations: what a filing says only in its notes (how D&A splits between cost of revenue and SG&A, R&D embedded in cost of revenue, special items mentioned in the text) is not in the data, so check an item against the filing before you rely on it for a single company.

> The rules of this view were developed with the help of licensed Compustat data and documentation; its values are computed only from public SEC filings. Compustat is a registered trademark of S&P Global Inc.; edgarjure is not affiliated with or endorsed by S&P Global, and the view is not a substitute for its data.

Two expense-classification questions cannot be answered from the companyfacts API at all: *where* a filer's D&A sits (own income-statement line, or embedded in cost of revenue or SG&A?) and what its custom extension expense lines contain (Amazon's Fulfillment and Technology & content). `(e/enable-fsds!)` turns on a local cache of the SEC's quarterly [Financial Statement Data Sets](https://www.sec.gov/data-research/sec-markets-data/financial-statement-data-sets) (downloaded on first use into `~/.edgarjure/fsds`, shared across all companies), and the `:reclassified` income view then uses statement placement to guard the D&A strip and the R&D fold-in (R&D disclosed only in the notes already sits inside another expense line), and extension-tag values as reclassification operands (e.g. AMZN's technology line as `"R&D Expense (Reclassified)"`):

```clojure
(e/enable-fsds!)                        ; opt-in; quarter files are 50-130 MB
(e/income "AMZN" :view :reclassified)   ; SG&A now includes Fulfillment + Technology,
                                        ; R&D Expense (Reclassified) = the technology line
(e/disable-fsds!)                       ; turn off (cached quarter files are kept)
```

A lookup that fails throws, since the values would otherwise be those without FSDS; for a quarter that the SEC has not published yet, a warning is printed. FSDS operands apply to 10-K periods only. 10-Q queries never trigger FSDS downloads, and the annual rows they use for Q4/LTM are reclassified without FSDS, so a derived Q4 never mixes the two rule regimes.

### Industry Routing

Banks, insurers, and REITs use fundamentally different income statement line items (Net Interest Income, Provision for Credit Losses, Premiums Earned, Rental Revenue, Property Operating Expense). edgarjure auto-detects them from the company's SIC code — banks 6000–6199 and 6712, insurers 6300–6399 and 6411, REITs 6798 (plus real-estate operators 6500–6553) — and switches concept chains. Coverage is partial and grows via the unmapped-concepts feedback loop (below):

```clojure
(e/income "JPM")                        ; auto-routes to bank chains
(e/income "MET")                        ; auto-routes to insurance chains
(e/income "SPG")                        ; auto-routes to REIT chains (SIC 6798)
(e/income "JPM" :industry :standard)    ; force the generic chains
```

When the SIC code cannot be read, the call throws rather than fall back to the generic chains; an explicit `:industry` skips the lookup.

### Foreign Filers and IFRS

A foreign company files its annual report on Form 20-F (Canadian companies on Form 40-F) and interim reports on Form 6-K. The statement functions read these like a 10-K and a 10-Q, so nothing changes in the call:

```clojure
(e/income   "TSM" :shape :wide)    ; Taiwan Semiconductor, IFRS, in TWD
(e/balance  "SAP")                 ; IFRS, in EUR
(e/cashflow "BABA")                ; Alibaba: US GAAP on Form 20-F, in CNY
(e/income   "RY")                  ; Royal Bank of Canada: Form 40-F, IFRS, bank lines
(e/income   "TM")                  ; Toyota: US GAAP until fiscal 2020, IFRS since
(e/ratios   "NVO" :shape :wide)
(e/income   "SHEL" :form "10-Q")   ; interim figures from Form 6-K
```

- **Forms.** `:form "10-K"` (the default) also reads the facts of Forms 20-F and 40-F, `:form "10-Q"` those of Form 6-K; `"20-F"`, `"40-F"` and `"6-K"` ask for the same. `e/panel` does likewise, so one panel can hold domestic and foreign companies.
- **IFRS.** About half of the foreign filers report under US GAAP and are read through the usual chains. The others report under IFRS, whose tags are different ones (`Revenue`, `ProfitLossFromOperatingActivities`, `EquityAttributableToOwnersOfParent`). They are mapped to the same line items, so `"Revenue"`, `"Operating Income"`, `"Total Assets"` or `"Free Cash Flow"` mean the same for both, and the identities of `:view :standardized` and `e/ratios` work unchanged. Look at the chains with `(e/concepts-for :income :taxonomy "ifrs-full")`. A few lines exist only under IFRS: `"Finance Income"`, `"Lease Liability (Current)"` and `"Lease Liability (Non-Current)"` (IFRS 16 has one kind of lease), `"Total Borrowings"`, `"Lease Payments"`.
- **A change of standard.** A company with years under both standards gets one statement over all of them. For a year it reported under both, the figures of its current standard win.
- **Currency.** Values are in the currency the company reports in; `:unit` says which. Many foreign filers add a translation into US dollars for the latest year: a row of its own, and in `:shape :wide` a column `"Revenue (USD)"` beside `"Revenue"`.
- **Reclassified view.** The rules for the income statement are not applied to a company that reports under IFRS, as for banks: `:view :reclassified` is then `:standardized` with the first-reported values of each annual report. The rules for the balance sheet are applied, and the debt includes the lease liabilities of IFRS 16.
- **Limits.** Interim figures depend on what a company tags on Form 6-K, which is voluntary: of 260 random foreign filers, 119 tag none, 76 tag half-years only, which give no single quarters and no trailing twelve months, and 60 tag quarters. Insurers and REITs under IFRS get the standard lines, banks a part of the bank lines (IFRS has no tag for all income other than interest). Per-share figures of an American depositary share are not converted from those of the ordinary share.

### Concept Chains, Coverage, and Benchmarking

The library decides which XBRL tags map to "Revenue", "Net Income", etc. by looking up each label in a list of candidate tags (trying the most common one first, then falling back to alternatives). Chains live in EDN files under `resources/edgar/concepts/` and are exposed both as public vars and through an inspection API:

```clojure
edgar.financials/income-statement-concepts     ; standard chains as data
(e/concepts-for :income :industry :bank)       ; active chains + file metadata
(e/concepts-for :balance :taxonomy "ifrs-full") ; the chains for IFRS filers
(e/income "AAPL" :concepts my-custom-chains)   ; per-call override

;; Coverage feedback loop: what did the chains miss?
(e/unmapped-concepts :top 20)   ; us-gaap concepts seen in facts but unmatched
(e/save-unmapped-concepts!)     ; persist to ~/.edgarjure/unmapped-concepts.edn
(e/clear-unmapped-concepts!)    ; reset the in-memory registry

;; Quantify agreement with a benchmark of your own (database extract, hand-collected)
(require '[edgar.validation :as validation])
(validation/compare-to-benchmark "AAPL"
  [{:line-item "Revenue" :end "2023-09-30" :val 383285000000}]
  :date-tolerance-days 10)   ; month-end vs exact 52/53-week dates
;=> {:match-rate 1.0 :matched [...] :mismatched [] :missing []}
```

For bulk standardization work, `edgar.fsds` downloads the SEC Financial Statement Data Sets (quarterly DERA dumps with every filer's numeric facts, statement placement, and company extension tags — things the companyfacts API lacks):

```clojure
(require '[edgar.fsds :as fsds])
(def zip (fsds/download-quarter! 2026 1 "/data/fsds"))
(def sub (fsds/load-table zip :sub))          ; also :num :pre :tag

;; Statement placement + extension tags for one filing:
(def adsh (-> (fsds/find-submissions sub :cik "1018724" :form "10-K")
              (ds/column :adsh) first))
(fsds/presentation (fsds/load-table zip :pre) adsh :stmt "IS")
;; AMZN's income statement includes FulfillmentExpense and
;; TechnologyAndInfrastructureExpense — extension tags invisible to the
;; companyfacts API; fsds/facts-for returns their values, and
;; fsds/statement-placement tells you which statement any tag sits on
;; (e.g. is D&A a separate income statement line, or embedded in COGS?).
```

### Panel Datasets

```clojure
(e/panel ["AAPL" "MSFT" "GOOG"] :concept "Assets")
(e/panel ["AAPL" "MSFT" "GOOG"] :concept ["Assets" "NetIncomeLoss"] :form "10-Q")
;; Only periods that end in 2015 or later (:end-date for the other bound)
(e/panel ["AAPL" "MSFT" "GOOG"] :concept "Assets" :start-date "2015-01-01")

;; Pivot long → wide: one row per [ticker end] for panel input, one column per concept
(e/pivot some-facts-ds)
```

A company whose facts cannot be read (unknown ticker, no XBRL facts, HTTP error) is left out of the panel; a warning names it, and the metadata lists all of them:

```clojure
(:failed (meta (e/panel ["AAPL" "NOSUCH"] :concept "Assets")))
;=> [{:ticker "NOSUCH" :type :edgar.company/unknown-ticker :message "Unknown ticker: NOSUCH"}]
```

`e/pivot` keeps one value per cell: the longest window wins, then the latest `:filed`; 10-K quarterly-footnote rows (3/6/9-month windows) are dropped, so 10-K input pivots to annual values only. Units are never mixed — a concept reported in several units gets one `"<concept> (<unit>)"` column per unit. Columns: `:ticker` (panel input) and `:end`, then the concepts alphabetically.

```clojure
(e/pivot (e/panel ["AAPL" "MSFT"] :concept ["Assets" "NetIncomeLoss"] :form "10-K"))
;=> | :ticker | :end       | Assets       | NetIncomeLoss |
;   | AAPL    | 2025-09-27 | 359241000000 | 112010000000  |
;   | AAPL    | 2024-09-28 | 364980000000 |  93736000000  |
;   ...
```

### Form Parsers

`e/obj` dispatches on the filing's form type through the `filing-obj` multimethod; `edgar.api` loads all built-in parsers, and unparsed forms return `{:form ... :raw-html ...}`.

**Forms 3, 4, 5 — Beneficial Ownership (initial, changes, annual):**

```clojure
(-> (e/filing "AAPL" :form "4") e/obj)
;=> {:form "4" :period-of-report "..."
;    :issuer {:cik "0000320193" :name "Apple Inc." :ticker "AAPL"}
;    :reporting-owner {:name "..." :is-officer? true :officer-title "CEO" ...}
;    :reporting-owners [{:name "..." ...}]   ; every owner of a joint filing
;    :transactions [{:type :non-derivative :coding "S" :shares 50000.0
;                    :price 185.50 :acquired-disposed "D" ...}]
;    :holdings []}

(-> (e/filing "AAPL" :form "3") e/obj)
;=> {:form "3" ...
;    :transactions []
;    :holdings [{:type :derivative :security-title "Restricted Stock Unit"
;                :underlying-title "Common Stock" :underlying-shares 301040.0 ...}]}
```

All three (plus their `/A` amendments) share the ownership XML schema and one parser (`edgar.forms.ownership`). Form 3 carries initial holdings, Form 4 transactions, Form 5 the annual statement with both. `:reporting-owner` is the first owner; amendments also carry `:date-of-original-submission`.

**Schedules 13D/13G — >5% Beneficial Ownership (XML era, filed Dec 2024+):**

```clojure
(-> (e/filing "AAPL" :form "SCHEDULE 13G") e/obj)
;=> {:form "SCHEDULE 13G" :schedule :13g
;    :security-class "Common Stock" :event-date "03/31/2026" :rules ["Rule 13d-1(b)"]
;    :issuer {:cik "0000320193" :name "Apple Inc" :cusip "037833100"}
;    :reporting-persons [{:name "..." :aggregate-owned 1.099E9
;                         :percent-of-class 7.48 :types ["IA"] ...}]}
```

The 13D and 13G XML schemas spell their fields differently; both normalize to the same shape, and activist group filings yield one entry per reporting person. `:rules` and `:types` are always vectors (`[]` when absent) — a filer may list several (`["IA" "PN"]`). Legacy `SC 13D`/`SC 13G` filings (pre-Dec-2024, HTML/text) fall through to the default raw-HTML result.

**13F-HR — Institutional Holdings (XML era, 2013 Q2+):**

```clojure
(-> (e/filing "BRK-A" :form "13F-HR") e/obj)
;=> {:form "13F-HR"                      ; "13F-HR/A" for amendments
;    :period-of-report "2026-06-30"
;    :report-type "13F HOLDINGS REPORT"
;    :is-amendment? false
;    :table-entry-count 89
;    :table-value-total 299253556246
;    :manager {:name "..." :street "..." :city "..." :state "..." :zip "..."}
;    :holdings <tech.ml.dataset>         ; :name :cusip :value :shares :put-call :voting-sole ...
;    :total-value 299253556246}          ; sum of the :value column
```

Also returned: `:form13f-file-number`, `:other-managers-count`, and on amendments `:amendment-number` and `:amendment-type`. Dollar values are as filed — whole dollars in filings made from January 2023 on, thousands of dollars before.

**NPORT-P — Portfolio of a Mutual Fund or ETF (since 2019):**

```clojure
(-> (e/fund-filings "VOO" :form "NPORT-P") first e/obj)
;=> {:form "NPORT-P" :period-of-report "2026-09-30" :fiscal-year-end "2026-12-31"
;    :registrant {:cik "0000036405" :name "VANGUARD INDEX FUNDS" ...}
;    :series {:id "S000002839" :name "VANGUARD 500 INDEX FUND" ...}
;    :net-assets 1.7297785255333E12
;    :monthly-returns [{:class-id "C000007773" :returns [-0.0765741 2.71106548 -0.3572591]} ...]
;    :monthly-flows [{:sales 3.18E10 :reinvestment 1955.45 :redemption 1.48E10} ...]
;    :holdings <tech.ml.dataset>         ; 518 rows
;    ...}
```

`:holdings` has one row per position: `:name :title :cusip :isin :ticker :lei :balance :units :currency :value :percent` (of net assets) `:payoff :asset-category :issuer-category :country :restricted? :fair-value-level`, for debt `:maturity :coupon-kind :rate`, and for derivatives `:derivative` (`"forward"`, `"future"`, `"swap"`, `"option"`, ...) with `:underlying :counterparty :notional :unrealized :expiration :put-call :strike` and the two sides of a currency forward. Values are US dollars, percentages in percent. Returns and flows cover the three months up to the date of the portfolio, oldest first. Funds file monthly, and the SEC publishes the last month of each fiscal quarter, 60 days later. Money market funds file another form.

**Form D — Private Placements (since 2009):**

```clojure
(e/obj (e/filing-by-accession "0002163917-26-000002"))
;=> {:form "D" :issuer {:cik "0002163917" :name "ACON Latin America Opportunities Fund VI, L.P." ...}
;    :industry "Pooled Investment Fund" :fund-type "Private Equity Fund"
;    :total-offering 400000000 :amount-sold 0 :first-sale-date nil :investors 0
;    :exemptions ["06b" "3C" "3C.7"]     ; Rule 506(b), Investment Company Act 3(c)(7)
;    :security-types #{:equity :pooled-fund-interests}
;    :related-persons [{:name "..." :relationships ["Executive Officer"] ...} ...]
;    ...}
```

The full list of keys is in the docstring of `edgar.forms.formd/parse-formd`. `:total-offering` and `:remaining` can be `:indefinite`. An amendment (`"D/A"`) names the notice it amends in `:previous-accession-number`. Most issuers are private companies without a ticker; `(e/daily-filings "2026-11-25" :form "D")` lists the notices of a day.

**DEF 14A — Executive Pay (proxy statements since 2007):**

```clojure
(e/exec-comp (e/filing "AAPL" :form "DEF 14A"))
;=> |     :name |               :position | :year | :salary | :stock-awards | :non-equity-incentive |  :other |   :total | :adds-up? | ...
;   |  Tim Cook | Chief Executive Officer |  2025 | 3000000 |      57535293 |              12000000 | 1759518 | 74294811 |      true |
;   |  Tim Cook | Chief Executive Officer |  2024 | 3000000 |      58088946 |              12000000 | 1520856 | 74609802 |      true | ...
```

```clojure
(e/pay-vs-performance (e/filing "AAPL" :form "DEF 14A"))
;=> |       :end |     :peo | :peo-total | :peo-actually-paid | :neo-average-total |   :tsr | :peer-tsr |  :net-income | ...
;   | 2025-09-27 | Mr. Cook |   74294811 |          108423733 |           23812358 | 233.88 |    279.51 | 112010000000 |
;   | 2024-09-28 | Mr. Cook |   74609802 |          168980568 |           27178896 | 207.59 |    206.32 |  93736000000 | ...
```

`e/pay-vs-performance` gives the pay-versus-performance table that proxy statements have since 2023: for each of up to five fiscal years the total pay of the chief executive (`:peo-total`), the "compensation actually paid" (`:peo-actually-paid`, the total with stock and option awards at their value of the year), the averages of both for the other named executives, the return of the stock and of the peer group (`:tsr`, `:peer-tsr`: the value of 100 dollars put in at the start of the table's first year), `:net-income`, and the measure the company picked as the most important one for its pay (`:measure-name`, `:measure`). This table is tagged in XBRL, so it is read exactly; a year with two chief executives has a row for each. Of 60 random proxy statements of spring 2026, 50 have the table, with 268 rows, and 259 of them name the chief executive (two filings tag no name). `e/obj` of a proxy statement has the same dataset under `:pay-versus-performance`.

One row per executive and fiscal year of the Summary Compensation Table, with the columns `:name :position :year :salary :bonus :stock-awards :option-awards :non-equity-incentive :pension-change :other :total :adds-up?`. `e/exec-comp` takes any filing, so it also reads a 10-K that has the table in its Item 11; `e/obj` of a proxy statement gives the same dataset under `:executive-compensation`. The table is plain HTML and every company lays it out in its own way, so each row says in `:adds-up?` whether its parts sum to the total. In 355 random proxy statements of 2008 to 2026 it was found in 286 of the 290 that mention one, and 98% of the 2,894 rows add up (the same on the half that was not looked at while writing the parser; most of the others are slips in the filings). For the 76 of them that tag the pay of the chief executive in XBRL (since 2023), the total of the table is that of the tag in 74, and the other two tag another number than their table shows. Tables set in plain text are not read.

### Bulk Downloads

```clojure
(require '[edgar.download :as download])

(download/download-filings! "AAPL" "/data/filings" :form "10-K" :limit 5)
(download/download-filings! "AAPL" "/data/filings" :form "10-K" :skip-existing? true)

;; Batch with bounded parallelism
(download/download-batch! ["AAPL" "MSFT" "GOOG"] "/data/filings"
                           :form "10-K" :limit 3 :parallelism 4)

;; Raw quarterly index files, written to dir/<year>/QTR<q>/<type>.idx
(download/download-index! 2020 2024 "/data/index" :type "master")   ; "company" (default) | "form" | "master"

;; All functions return structured envelopes:
;; {:status :ok :path "..."} or {:status :skipped ...} or {:status :error ...}
```

## Namespace Reference

`edgar.core` (HTTP, caching, rate limiting) sits at the bottom; `edgar.company`, `edgar.filings`, and `edgar.filing` build on it, with extraction, tables, form parsers, and downloads on top of `edgar.filing`. `edgar.xbrl` feeds `edgar.financials` (which uses `edgar.reclass` and, when enabled, `edgar.fsds`) and `edgar.dataset`. `edgar.api` wraps all of them.

| Namespace | Role |
|---|---|
| `edgar.api` | Unified entry point — wraps all namespaces; arguments Malli-validated |
| `edgar.core` | HTTP client, in-memory caches (JSON: 5 min metadata / 1 hr XBRL; raw documents: 64 entries, 1 hr; both bounded in size), opt-in cross-session disk cache, timeouts, exponential backoff retry, Bucket4j rate limiter (9 req/s) |
| `edgar.schema` | Malli schemas and the `validate!` helper that `edgar.api` checks arguments with |
| `edgar.company` | Ticker↔CIK resolution, entity search, shaped metadata |
| `edgar.filings` | Filing index queries, pagination for large filers, amendment handling, daily and quarterly master indexes, EFTS full-text search |
| `edgar.filing` | Individual filing content, accession number lookup, filing index, save to disk, `filing-obj` multimethod, exhibit API |
| `edgar.funds` | Mutual funds and ETFs: ticker → series, filings of one fund (`e/fund`, `e/fund-filings`) |
| `edgar.download` | Bulk downloader — single company and batch, structured result envelopes |
| `edgar.xbrl` | XBRL company-facts → `tech.ml.dataset` with labels; concept discovery; cross-sectional frames |
| `edgar.instance` | The facts of one filing from its XBRL instance document, with dimensions and company tags (`e/filing-facts`) |
| `edgar.financials` | Income statement, balance sheet, cash flow; four views; line-item resolution; imputation; industry routing; quarterly/LTM; `:as-of` |
| `edgar.reclass` | Reclassification rule engine — EDN rulesets that put line items on one footing (`:view :reclassified`) |
| `edgar.ratios` | Financial ratios per fiscal year or over the last twelve months, from the three statements (`e/ratios`) |
| `edgar.validation` | Compares statements with a benchmark of your own (database extracts, hand-collected figures) |
| `edgar.fsds` | SEC Financial Statement Data Sets (DERA quarterly dumps) — download, load as datasets, placement/extension queries, the `e/enable-fsds!` cache |
| `edgar.extract` | Item-section extraction (10-K, 10-Q, 8-K; HTML and plain text); batch mode |
| `edgar.dataset` | Panel datasets, filing-list datasets, pivot helpers |
| `edgar.tables` | HTML table extraction → `tech.ml.dataset` |
| `edgar.forms` | Central loader for the built-in form parsers (required by `edgar.api`) |
| `edgar.forms.ownership` | Forms 3/4/5 parser (beneficial ownership: initial holdings, insider trades, annual statements; includes `/A` amendments) |
| `edgar.forms.form13f` | 13F-HR parser (institutional holdings, XML era 2013 Q2+) |
| `edgar.forms.schedule13` | Schedule 13D/13G parser (>5% beneficial ownership, XML era Dec 2024+) |
| `edgar.forms.nport` | NPORT-P parser (portfolio of a mutual fund or ETF) |
| `edgar.forms.formd` | Form D parser (private placements, since 2009) |
| `edgar.forms.def14a` | Executive pay from proxy statements (`e/exec-comp`, `e/pay-vs-performance`) |
| `edgar.forms.xml` | Shared XML helpers for the form parsers (namespace-prefix-tolerant tag matching; external entities disabled) |
| `edgar.pages` | Internal: printed page numbers and page references of filings, for `e/items` — not a public API |
| `edgar.references` | Internal: items whose text is in another document or place of the filing, and the MD&A there, for `e/items` — not a public API |
| `edgar.text` | Internal: readable text of filings (HTML and plain text), for `e/text`, `e/items` and `e/tables` — not a public API |
| `edgar.util` | Internal helpers (date parsing, period windows, restatement dedup) — not a public API |

## Conventions

- **CIKs come back as zero-padded 10-digit strings** — in every returned map and dataset (`"0000320193"`), so results join directly; CIK inputs may be strings (with or without leading zeros) or integers
- **Options as keywords or a single map** — `(e/income "AAPL" :form "10-Q")` and `(e/income "AAPL" {:form "10-Q"})` are equivalent
- **Long-name aliases** — `e/income-statement`, `e/balance-sheet`, `e/cash-flow`, and `e/search-companies` are the same vars as their short names
- **`:n` picks the nth item, 0-indexed** (`e/filing`, `e/tables`) — out of range returns nil, never an exception
- **Invalid arguments and unknown options throw** `ex-info` with `:type ::edgar.schema/invalid-args` — filing-content functions also check the filing map (`:cik` and `:accessionNumber`)

## Rate Limits and Caching

SEC enforces a `User-Agent` header and a rate limit of ~10 requests/second. edgarjure handles both automatically: `e/init!` sets the header (a request made before it throws an error pointing to `e/init!`), and a Bucket4j rate limiter spaces requests evenly at 9 per second. Failed requests retry with exponential backoff on 429/5xx (initial attempt plus up to 3 retries, sleeping 2s → 4s → 8s between attempts), and so does one that gets no answer within 30 seconds. A whole request may take 10 minutes; bind `edgar.core/*read-timeout-ms*` and `edgar.core/*transfer-timeout-ms*` to change these limits (the latter for FSDS downloads over a slow connection).

All HTTP responses are cached in memory: JSON for 5 minutes (metadata) or 1 hour (XBRL facts); raw documents (filing HTML, indexes) in a bounded cache (64 entries, 1 hour), so repeated content access on the same filing hits the network once. Each of the two caches also stays within a share of the heap: with 4 GB, the facts of some 50 large companies fit, and a longer run fetches the earlier ones again. The 30–60 MB quarterly index files bypass the in-memory cache. For cross-session persistence — batch jobs, repeated research runs — enable the opt-in disk cache:

```clojure
(e/enable-disk-cache!)          ; ~/.edgarjure/http-cache
(e/disk-cache-stats)            ;=> {:dir "..." :entries 42 :bytes 12345678}
(e/clear-disk-cache!)           ; delete all entries
(e/disable-disk-cache!)
```

Disk entries expire after 24 hours for JSON endpoints and the daily-changing full-index/daily-index files, and after 30 days for filing documents (published filings are immutable); both are configurable (`:dir`, `:ttl-json-ms`, `:ttl-raw-ms`).

## Development

```bash
# Start REPL (random port, written to .nrepl-port)
clj -M:nrepl

# Run offline unit tests (451 tests, 2866 assertions, no network)
clj -M:test

# Run live integration tests (51 tests, 315 assertions; manual only, requires network)
clj -M:test-integration
```

```clojure
(require '[edgar.api :as e]
         '[tech.v3.dataset :as ds])

(e/init! "Your Name your@email.com")

;; Clear the in-memory cache when testing fresh fetches
(edgar.core/clear-cache!)
```

## License

Apache-2.0 — see [LICENSE](LICENSE).
