# Changelog

All notable changes to edgarjure are documented here.

## [Unreleased]

## [0.5.17] — 2026-12-30

### Added
- Financial statements and ratios for foreign filers. `e/income`, `e/balance`, `e/cashflow`, `e/financials` and `e/ratios` now work for companies that file their annual report on Form 20-F or 40-F: `(e/income "TSM")`, `(e/balance "SAP")`, `(e/ratios "NVO")`. Until now they returned nothing for them. Of 1,231 companies that filed a 20-F or 40-F between October 2025 and September 2026, 260 were drawn at random to build this: 139 report under US GAAP, 114 under IFRS (some of them after years under US GAAP), and 7 tag no statements.
  - `:form "10-K"`, the default, also reads the facts of Forms 20-F and 40-F, and `:form "10-Q"` those of Form 6-K; `"20-F"`, `"40-F"` and `"6-K"` ask for the same. `e/panel` reads them too, so a panel can hold domestic and foreign companies.
  - Companies that report under IFRS are read through new chains of the IFRS taxonomy (`ifrs-full`), with the labels of the US GAAP chains wherever the line is the same: `resources/edgar/concepts/ifrs-income-statement.edn`, `ifrs-balance-sheet.edn`, `ifrs-cash-flow.edn` and, for banks, `ifrs-bank-income.edn`; `(e/concepts-for :income :taxonomy "ifrs-full")` shows them, and `edgar.financials` has them as `ifrs-income-statement-concepts` and so on. The tags were chosen by how many of the 114 IFRS filers use them. In their 883 fiscal years with a balance sheet, under `:view :standardized`, total assets, total liabilities and both equity lines have a value in all, cash in 99%, net income in 96%, operating cash flow in 94%, pre-tax income in 93%, capital expenditure in 86%, revenue in 75% and operating income in 71% (many of these companies have no revenue yet, and IFRS does not require an operating profit line). `e/ratios` gives ratios for all 114. Total assets equal total liabilities and equity in 850 of 853 years, and gross profit is revenue less cost of revenue in 377 of 421.
  - New line items that only IFRS has: `"Finance Income"`, `"Net Finance Income (Cost)"`, `"Share of Profit of Associates"`, `"Depreciation and Amortization Expense"`, `"Right-of-Use Assets"`, `"Lease Liability (Current)"`, `"Lease Liability (Non-Current)"`, `"Lease Liabilities"`, `"Total Borrowings"`, `"Lease Payments"`, and for banks `"Fee and Commission Income"`, `"Fee and Commission Expense"`, `"Net Fee and Commission Income"` and `"Trading Income"`.
  - A company with years under both standards (Toyota: US GAAP until fiscal 2020, IFRS since) gets one statement over all its years; for a year reported under both, the figures of its current standard win.
  - `:view :reclassified`: the debt lines of the balance sheet include the lease liabilities of IFRS 16. The rules for the income statement are not applied to a company whose current standard is IFRS; the view is then `:standardized` with the first-reported values of each annual report, as it is for banks.
  - Not there: single quarters and trailing twelve months for companies that tag only half-years on Form 6-K (76 of the 260; 119 tag no interim figures at all, 60 tag quarters); IFRS chains for insurers and REITs, which get the standard lines; a total of income other than interest for IFRS banks.
- `e/concepts-for` takes `:taxonomy "ifrs-full"`.
- `e/filing-facts` reads all XBRL facts of one filing as a dataset, from its instance document: `(e/filing-facts (e/filing "AAPL" :form "10-K") :concept "RevenueFromContractWithCustomerExcludingAssessedTax" :axis "ProductOrServiceAxis")` gives Apple's revenue by product. Unlike `e/facts`, which has one value per concept and period and only the standard tags, it has the values broken down along an axis (segments, products, countries, debt instruments, classes of stock), the tags a company defines for itself, the cover page and other text facts, and forms outside the company-facts endpoint. Columns `:taxonomy :concept :dimensions :unit :start :end :val :text :decimals`; `:dimensions` maps each axis to its member. Options `:concept`, `:axis`, `:dimensions?` (false: only the values of the whole company) and `:text-blocks?` (the notes tagged as a whole, as readable text). For every filing with XBRL, the instance exhibits of 2009 to 2019 included; the instance of a large bank (15 MB, 7,700 facts) is read in a third of a second. Checked against `e/facts` on 48 annual and quarterly reports of 14 companies from 2011 to 2026: of 29,795 values there, 29,708 are the same here; 78 are values for a single day, which the endpoint has as a point in time, and 9 are par values of millionths of a dollar that it rounds. New namespace `edgar.instance`.
- `e/pay-vs-performance` reads the pay-versus-performance table of a proxy statement (since 2023) as a dataset with one row per fiscal year: `(e/pay-vs-performance (e/filing "AAPL" :form "DEF 14A"))`. Columns `:start :end :peo :peo-total :peo-actually-paid :neo-average-total :neo-average-actually-paid :tsr :peer-tsr :net-income :measure-name :measure`. The table is tagged in XBRL and is read from the tags, not from the HTML. A year with two chief executives has a row for each, named after the person the pay is tagged with. Of 60 random proxy statements of March and April 2026, 50 have the table, with 268 rows; 259 name the chief executive, and the two filings of the others tag no name. `e/obj` of a `DEF 14A` has the dataset under `:pay-versus-performance`.

### Changed
- `:shape :wide` of a statement: when a line item is reported in two units, the unit with the most values in the statement keeps the plain column name and only the other one is named `"<line item> (<unit>)"`. Before, both columns carried their unit. Foreign filers often add a translation of the latest year into US dollars, which would have renamed every column of their statements.

## [0.5.16] — 2026-12-29

### Fixed
- `e/items`, `e/text` and `e/tables` read filings again whose HTML has hundreds of `<div>` elements inside each other. 0.5.15 refused them with `:edgar.text/nested-too-deeply`: 8 of the 109,450 10-Ks (variants and amendments included) of 2001 to 2010, seven of them filed between December 2008 and March 2009 (FPIC Insurance, ATC Technology). A `<div>` more than 100 levels deep that begins and ends with another `<div>` now gives way to its content, which does not change the text, and all 8 are read. (The deeply nested filings were found by counting tags.) In 37 of these, the 16 deepest and a sample of the rest, all items, the text and the tables are the same as those read from the unchanged document.

## [0.5.15] — 2026-12-29

### Added
- `e/exec-comp` reads executive pay: the Summary Compensation Table of a proxy statement (or of a 10-K with the table in its Item 11) as a dataset with one row per executive and fiscal year: `(e/exec-comp (e/filing "AAPL" :form "DEF 14A"))`. Columns `:name :position :year :salary :bonus :stock-awards :option-awards :non-equity-incentive :pension-change :other :total :adds-up?`; the last one says whether the parts sum to the total. The table is untagged HTML in as many layouts as there are companies. Read: names and positions in one cell, in two or on lines of their own, years in either order or stacked in a cell, raised and bracketed marks of notes, headers over several rows, two columns of stock awards, a second total without the change in pension value, and tables cut by a page break. Checked on 355 random proxy statements of 2008 to 2026: found in 286 of the 290 that mention the table, 98% of 2,894 rows add up (97.7% on the half not looked at during the work), and of the 76 filings that tag the pay of the chief executive in XBRL, 74 have the same total in the table and two tag another number than their table shows. Tables set in plain text are not read. New namespace `edgar.forms.def14a`.
- `e/obj` parses three more forms:
  - `NPORT-P`, the portfolio of a mutual fund or ETF: net assets, monthly returns and flows, and `:holdings` with a row per position, derivatives and currency forwards included.
  - `D` and `D/A`, the notice of a private placement: issuers, related persons, industry, exemptions, amounts offered and sold, investors, commissions.
  - `DEF 14A`, a proxy statement, with the table of `e/exec-comp` under `:executive-compensation`.
- `e/fund` looks up a mutual fund or ETF by ticker (`"VOO"`), series id or class id, and `e/fund-filings` lists the filings of that one fund, which `e/filings` cannot tell from those of the other funds of its trust: `(-> (e/fund-filings "VOO" :form "NPORT-P") first e/obj :holdings)`. New namespace `edgar.funds`.
- `e/ratios` takes `:form "10-Q"`: one period per quarter, with income and cash flows summed over the last twelve months and balances of the quarter end. The fiscal year ends among them have the same ratios as without the option.

### Changed
- The view with reclassified line items is `:view :reclassified`, and its items have names in plain words, such as `"SG&A (Reclassified)"`, `"Operating Income (Reclassified)"` and `"Long-Term Debt (Reclassified)"`; the README lists all of them. The values are the same. The ids of the rules (`:rule`) follow, and the `:notes` of each rule describe what it does.
- Match rates are no longer part of the library.
- `e/obj` of a `DEF 14A`, `NPORT-P` or `D` filing returns the parsed form and no `:raw-html`; `e/html` has the document.
- `e/items` and `e/text` leave out the running page headers and footers of a filing. A filing that imitates printed pages repeats a link `Table of Contents` on every page, and often the name of the company, `PART II`, `Index to Financial Statements` or `NOTES TO CONSOLIDATED FINANCIAL STATEMENTS (CONTINUED)`; each was a paragraph or line of its own in the text, 30 to 80 times in a long item. **The text of most filings gets shorter**: by 1% on average, by up to 4% of a filing.
  - A header is a short paragraph (a line, in a plain-text filing) that the filing repeats at its page breaks and hardly anywhere else: next to a page break four times out of five, and at four page breaks or more, at one in ten for a filing of more than forty pages; three are enough when it ends in `(continued)`. A title that is repeated within the text (`Net sales` for every segment) stays, and so does a header where it stands away from a page break (the name of the company on the cover page).
  - A page break is where an HTML filing has a page number, a link to the contents, a `page-break` style, a `<page>` element or a rule (`<hr>`, when the rules of the filing stand at its page numbers and not under its titles), and where a plain-text filing has a `<PAGE>` line.
  - Links to the table of contents next to a page break are left out. Page numbers stay where they stayed before: in HTML filings and in `e/text`.
  - A sentence that runs over a page break is put together more often, since a header between its halves no longer hides that (it was sometimes read as the rest of the sentence).
  - Measured against 0.5.14. HTML: in all items of 779 10-Ks of 2001 to 2010, 53,500 paragraphs are gone from 4,200 items of 571 filings; 36 other paragraphs differ, sentences now in one piece; no item is lost and no title changed. Plain text: in all items of 407 10-Ks of 1996 to 2000, 9,500 lines are gone from 327 items of 239 filings and nothing else differs. `e/text` of those plain-text filings loses 9,700 lines; of 250 of the HTML filings, 18,900 paragraphs, 10,700 of them `Table of Contents`. In a sample of 1,305 pairs of sections of 10-Ks of consecutive years, 3% of the sentences that had moved are such repeats (31% before; in HTML filings 38%).
  - Not found: a header of a filing without page breaks of any kind, and the footers of the financial statements (`See accompanying notes`), which stand on too few pages. A title that stands at the top of many pages is taken for a header (`REPORT OF INDEPENDENT REGISTERED PUBLIC ACCOUNTING FIRM` in a filing with six such reports), and so is the heading `Table of Contents` of the contents page itself.

### Fixed
- `"R&D Expense"` has a value for companies that tag their research and development as `ResearchAndDevelopmentExpenseExcludingAcquiredInProcessCost` or `ResearchAndDevelopmentExpenseSoftwareExcludingAcquiredInProcessCost` (in some year 17 of 482 random US companies, software companies above all). The line was missing.
- `e/ratios`: ROE, ROA and Asset Turnover were missing or slightly off in a year whose opening balance sheet has a neighbour date with a single tagged item, such as the equity of January 1 after a change of accounting rules (Microsoft 2017, Caterpillar 2018).
- `e/items`, plain-text filings: the second line of the title of the MD&A no longer begins its text when the filing writes `OF OPERATION` without the s (17 of 956 random 10-Ks of 1996 to 2006), and `1. Business` or `Business` on the line below `Part I` is the title of Item 1 (the title was blank and the line stood in the text).
- `e/items`, `e/text` and `e/tables` no longer end in a `StackOverflowError` on a filing whose HTML is nested a thousand levels deep. A 10-K of 2005 with 1,398 `<PAGE>` tags, none of them closed, had each page inside the one before. A `<page>` element is now read as empty, with its content behind it, and inline elements nested more than 100 levels deep (`<font>` that is never closed) give way to their content; neither changes the text. A document that is still more than 250 levels deep throws `ex-info` with `:type :edgar.text/nested-too-deeply` and the `:depth`.

## [0.5.14] — 2026-12-27

### Fixed
- `e/items`, from a rerun of a consumer on 0.5.13 (checked on 1,200 random 10-Ks of 1996 to 2010 and 4,400 plain-text filings, old against new: about 130 items changed, no section of an item lost):
  - An item that only a table of contents names is its entry there and no more. Before, such an item ran from its entry to the next heading found, through the rest of the contents (Item 1A of a 10-K without risk factors was `Item 2. Description of Property 15 Item 3. ...`) or through the whole filing (Item 1 of Entergy's 10-K for 2003: 136,722 words). An entry with nothing behind its title is left out, and so is every such item with `:remove-tables? true`, as before. In a 10-Q, `"I-1"` of a filing without a heading for its financial statements is now the text between the contents and the MD&A, without the rest of the contents.
  - A table of contents is recognized whatever white space its source has, and when it has several entries for an item (it was taken for a table that lays out the filing).
  - The PART I rule for a 10-K without an Item 1 heading no longer applies when the table of contents names Item 1 in several places between other items (Entergy 2008: Item 1 was 1 million characters).
  - `Item 1A. Directors and Executive Officers of the Registrant` in a 10-K of 2003 or 2004 is no Item 1A: a heading with a lettered number whose title begins as that of another item, which has its own heading, and has no word of the item's own title, ends the section before it and is no item.
  - A title over a line break of the source is whole (`PLAN OF OPERATION`, was `PLAN`), and a first word split after its first letter is put together (`Risk Factors`, was `R isk Factors`).
  - `Item 9.A CONTROLS AND PROCEDURES` is Item 9A (was Item 9 with the title `A CONTROLS ...`); the same for 1.A, 7.A and 9.B.
  - The links of the table of contents (`:method :contents-links`) no longer stand in for an item that has a short text under a heading of its own, unless the section they lead to begins with the title of the link, nor for a number that the filing uses for another item (`:original-id`). A filing whose links lead elsewhere had Items 3 and 4 replaced by a paragraph on forward-looking statements, and Items 6, 9 and 11 twice.
  - Plain-text filings: a heading with the part on its line is read (`PART I  ITEM 1. BUSINESS`; not `Part IV, Item 14` in a list of documents); a 10-K that goes from `PART I` or the line `BUSINESS` straight to the text has its Item 1 from there to Item 1A, 1B or 2, as HTML filings have; `ITEM I -- BUSINESS` is read; several headings out of place no longer hide each other (the matters put to a vote, numbered `Item 1.` to `Item 3.` within Item 4, were Items 1 to 3); and an index of the items at the end of the filing no longer stands for the sections. Of 88 10-Ks for fiscal 1998 that had under 1,000 characters of Item 1, 23 have it now; of 30 for 2003, 4.
  - An HTML filing made from a plain-text one has no `<PAGE>` in the text of its items, and not the page number in the paragraph above it (`e/text` too).
- The `:text` of an item of a plain-text filing has no SGML tags and no page numbers. Before, `<PAGE>` stood between the pages (85 times in Item 1 of Bank One's 10-K for 1998), under the page number, and, unless `:remove-tables? true` left the tables out, `<TABLE>`, `<CAPTION>`, `<S>`, `<C>` and the footnote tags around and within the tables. The page number goes with the `<PAGE>` line: a number alone on the line above it (`2`, `- 2 -`, `F-3`, `Page 2 of 30`) and one on the line itself (`<PAGE>   7`); a number elsewhere stays, and so do the page numbers of HTML filings and of `e/text`. A paragraph that runs over a page is in one piece again, as in HTML filings, and a page header that stood in the middle of it follows it as a paragraph of its own. For that, the first half must be a line of prose that stops in a lower-case word or a comma, and the second half must begin with a lower-case word, with up to four short lines between them. Line ends are `\n` throughout. Checked on 191 plain-text 10-Ks of fiscal 1998 and 2003 and 161 plain-text 10-Qs: no tag is left, the only lines lost are page numbers (about 15,000), and the items found are the same; the mark `:refers-to` changed for two items, since sentences are no longer cut by a page.

## [0.5.13] — 2026-12-27

### Added
- `e/ratios` gives the financial ratios of a company per fiscal year: Gross, Operating, EBITDA, Net and FCF Margin, Effective Tax Rate, ROE, ROA, Asset Turnover, Current and Quick Ratio, Debt to Equity, Debt to Assets, Net Debt to EBITDA and Interest Coverage. Long format with `:end`, `:ratio`, `:val` and the `:numerator` and `:denominator` it was computed from, or `:shape :wide` with one row per year: `(e/ratios "AAPL" :shape :wide)`. The values are those of `:view :compustat`, so what the year's own 10-K reported and never a later restatement; debt is `"DLTT (Compustat)"` plus `"DLC (Compustat)"`, lease liabilities included. ROE, ROA and Asset Turnover divide by the average of the opening and the closing balance. A ratio is left out when a part of it is missing or its denominator is not positive. `:as-of` and `:industry` as for the statements; annual only. `(e/ratio-definitions)` says what each ratio is made of. New namespace `edgar.ratios`.
- `e/facts` and `e/panel` take `:start-date` and `:end-date`, and `e/facts` takes `:limit`. The dates bound the end of the period of a fact (`:end`), both days included, not the day it was filed: `(e/panel ["AAPL" "MSFT"] :concept "Assets" :start-date "2015-01-01")`. `:limit` keeps the first rows, which are the latest periods.
- Every rule of `:view :compustat` says how often it is right. A rule in `(e/reclass-rules :income)` or `(e/reclass-rules :balance)` has a `:match-rate` with `:rate` and `:n`, and the rows of a statement carry the rate of their rule in a new column `:match-rate`. `:validation` of the ruleset describes the sample and has under `:targets` the rate of each item. Rules that need FSDS, and those that applied to no firm of the sample, have no rate.

### Changed
- `"XOPR (Compustat)"`, `"COGS (Compustat)"` and `"Gross Profit (Compustat)"` are there for many more companies. Many companies have no cost-of-revenue line: of about 5,000 firm-years of 415 randomly drawn US firms, XOPR had no value in 1,660 and COGS in 1,471. Now 492 and 646 are without one. **The values of XOPR change for companies that tag a total of costs and expenses; those of COGS for companies that tag a cost line as excluding depreciation.**
  - XOPR is the company's own total of costs and expenses (`CostsAndExpenses`) less DP and less the special-item charges in it, wherever that total is tagged (`:xopr-total-costs`). Before, this held only for companies without a cost-of-revenue and an SG&A line; for the others XOPR was COGS + XSGA, which misses every operating expense that is neither. COGS + XSGA stays for companies without the total (`:xopr`), and for the integrated oil presentation (`:xopr-oil-gas`: Chevron).
  - Without a cost line and without the total, XOPR is revenue less operating income before depreciation (`:xopr-from-operating-income`).
  - COGS of a company without a usable cost-of-revenue line, none tagged or one smaller than DP, is what is left of XOPR after XSGA (`:cogs-residual`: a value where there was none, and less sure than the others; the `:match-rate` of the row says so).
  - A cost line that the company tags as excluding depreciation and amortization (`CostOfGoodsAndServiceExcludingDepreciationDepletionAndAmortization` and its goods-only and services-only variants) is COGS as it stands (`:cogs-tagged-ex-da`). It is a new line item of the income statement in every view, `"Cost of Revenue (Excluding D&A)"`. Before, a company with only that line had no COGS, and one that also tags a cost of revenue had D&A taken off that.
  - `"OIADP (Compustat)"` built bottom-up, for companies without an operating income line, is only there when COGS + XSGA + DP reconcile with the total of costs and expenses, as before; the rule now says so in these words, since XOPR alone would always reconcile.
- `"RECT (Compustat)"` takes in more kinds of receivables. **The values of RECT change for the companies below.**
  - Current contract assets (`ContractWithCustomerAssetNetCurrent`: revenue recognized and not yet billed) and current receivables from related parties and affiliates are part of it (`:rect-components`). Both are new line items of the balance sheet in every view: `"Contract Assets (Current)"`, `"Related Party Receivables (Current)"`.
  - A company that tags a total of its receivables has the tax refund added (`:rect-total`).
  - `"Accounts Receivable"`, in every view, is also read from `AccountsAndOtherReceivablesNetCurrent`, `AccountsReceivableNet` (a balance sheet without a current section) and `AccountsAndNotesReceivableNet`, and `"Nontrade Receivables"` from `NontradeReceivables`, when the company has none of the tags read so far: 195 firm-years of the 415 firms have a RECT that had none.
  - Left out: unbilled receivables, retainage, costs in excess of billings and `OtherReceivables`.
- The rates of the rules (`:match-rate`, `:validation`) are measured on a larger sample.
- A 10-Q statement of `:view :compustat` has the items that need depreciation for the single quarters too. A 10-Q's cash flow statement runs from the start of the fiscal year, so there was no D&A for the three months of the second and third quarter, and the three-month rows of the income statement had no `"DP (Compustat)"`, `"COGS (Compustat)"`, `"Gross Profit (Compustat)"`, `"XOPR (Compustat)"` and `"OIBDP (Compustat)"` (`:val-q` of the year-to-date rows was right). Now the quarter's D&A is the year-to-date value less that of the quarter before, and the rows are there: 180 more rows for Apple. `:val-q` of an item made of such operands now comes from the three-month row, which can differ a little from the difference of two year-to-date rows when a later 10-Q restated one of them.
- `"DLTT (Compustat)"` and `"DLC (Compustat)"` are there for many more companies. **The values of these two items change for companies of the kinds below.**
  - A company without a long-term debt line of the usual tags had no DLTT. Now it is the sum of the kinds of debt the company tags one by one, convertible debt, the long-term part of a credit line, senior notes, secured debt and loans payable, and of its noncurrent lease liabilities (rule `:dltt-components`). A company without borrowings has its lease liabilities there, as Compustat has. The five kinds of debt are new line items of the balance sheet in every view: `"Convertible Debt (Non-Current)"`, `"Line of Credit (Non-Current)"`, `"Senior Notes (Non-Current)"`, `"Secured Debt (Non-Current)"`, `"Loans Payable (Non-Current)"`.
  - The same for DLC: notes payable, the current part of convertible debt and the current lease liabilities, when there is no current debt line (`:dlc-components`). New line items: `"Notes Payable (Current)"`, `"Convertible Debt (Current)"`.
  - A company that tags only `LongTermDebt`, current portion included, got that less the current portion, without leases (`:dltt-from-combined`). The noncurrent lease liabilities are added now.
  - `LongTermDebt` with no current portion tagged gave nothing; now it counts as long-term, with the leases, when the balance sheet has a current liabilities line (`:dltt-combined-no-current`). Without that line, as for REITs, the tag is total debt and there is still no DLTT.
- `"Stockholders Equity"` derived as total liabilities and equity less total liabilities (`:view :standardized` and `:compustat`, for companies that tag no equity total) leaves out redeemable noncontrolling interest and redeemable preferred stock, as `"Total Liabilities"` already did. Few companies have such values.
- `e/tables` reads more of a header and leaves out what is no data. On 109 filings of 2025 and 2026, 18,709 instead of 16,955 columns are numeric:
  - A header row that the table has again further down, for a second period or on a next page, is left out there, with its sub-header rows. Before, it was a data row, and every column of the table stayed text.
  - The last line of a header often has a note in the first column: `(Dollars in thousands)`, `In millions, except per share amounts`, `(Unaudited)`. It is part of the column names now. Before, the line was a data row, and `"Value"` or `"2026"` stood in the first row of each column. **A table with such a line and a single row of data has one row now, not two, so it needs `:min-rows 1`.**
  - Cells that hold only a zero-width space, as the filings of one filing agent do, are empty. Before, such a row was the header, and the columns were named `"​"`, `"​_1"`, `"​_2"`.
  - In a table that begins with an empty column, rows of text are data. Before, they were all taken for header lines, and a list of exhibits with its descriptions was no table at all.
  - A list set as a table, bullets or the marks of notes (`(1)`, `*`) with their texts, is no table.
  - A line above the header with a single cell over several columns, `Year Ended December 31,` above `2025` and `2024`, is part of their names: `"Year Ended December 31, 2025"`. Before, the line was dropped, since the header is the first row with two cells. **The names of such columns change** (in about 2,000 of the 6,700 tables of these filings).
  - The check boxes of the cover page and blocks of signatures (`/s/`) are no tables (173 of them in these filings).
  - A column with nothing but dashes has no values (nil) when the table has numbers in another column. Before, it was a column of the text `"—"`.
  - The marks of notes in the first column, `(1)`, `(2)`, stay text. Before, they were the numbers -1, -2.
  - A table without a header row keeps its first row. The first row with two cells was always the header, so a table that begins with its data, as many roll-forwards (`Balance, beginning of period`, `$1,507`) and tables of maturities (`2026`, `$11,337`) do, had that row as the names of its columns and not in its data. Now a first row with an amount, a percentage or a decimal is data, and the columns are `col_0`, `col_1`. Years, small whole numbers and the marks of notes do not count, since headers have them. In these filings 345 tables get their first row back, and 23 more columns are numeric. **Such tables have one row more, and their column names change.**
  - The check boxes of the cover page are also left out when they are letters of a symbol font (`x`, `o`, `¨`): the kinds of filer beside them tell (8 tables).
- Statements, `e/financials` and `e/panel` read the facts of transition reports: `:form "10-K"` takes those of a 10-KT (and 10-KT/A), `:form "10-Q"` those of a 10-QT. A company that changes the end of its fiscal year files a 10-KT for the months in between, and its balance sheet was only there as far as the next 10-K repeated it: for Mosaic at the end of 2013, 37 of the 38 line items of `:view :compustat` now come from the 10-KT. The months of the transition period are a period of their own in the income statement and the cash flow, without a `:duration-months`, and so is the period of the year before that the 10-KT compares them with (Mosaic: June to December 2012). Under `:view :compustat` a 10-KT counts as the 10-K that reported a value first. On 403 companies, the values of 5 change. `:form "10-KT"` gives the transition reports alone.
- `download-batch!` downloads `:parallelism` tickers at the same time, whatever the number, and starts the next ticker as soon as one is done. Before, no more than the number of processors plus two ran at a time, and each group of `:parallelism` tickers waited for its slowest one.

### Fixed
- A 10-K in an order of its own has its items. Honeywell, Morgan Stanley and others put their sections under titles and in places that Form 10-K does not know (`ABOUT HONEYWELL`, then `RISK FACTORS` on page 30), and name them in a table of contents whose entries are links, with an index of the items at the end. `e/items` read the index: Item 1A of Honeywell's 10-K for 2025 was `40 Quantitative and Qualitative ...`, Items 1B to 4 a page number each. Now an item for which the headings and the pages of an index give nothing, or under 500 characters under a heading that is not where the link points to, is the section that a link with the title of the item or its number leads to, up to the next item, with `:method :contents-links`: Risk Factors with 59,600 characters, Cybersecurity, Properties, Legal Proceedings and Mine Safety Disclosures for Honeywell; Items 1, 1A, 1B, 2, 3, 4 and 7A for Morgan Stanley; Item 10 for GE. Of 574 filings (214 10-Ks of 2023 to 2026, the others of 1996 to 2010), 7 items of 2 filings change and no other; of 17 more 10-Ks of over 8 million characters, 2 filings. A section of the filing's own that follows the item and that the contents do not name as an item is part of it (Navient's `Selected Historical Financial Information` runs on into the sections after it). 10-K only.
- The items of Part I of a 10-Q are found when the filing has `PART I` only in its table of contents. Many 10-Qs go from the contents straight to the financial statements, so that `Item 2. Management's Discussion and Analysis` came after the `PART II` of the contents: `"I-2"` was the entry of the contents, a page number, and the MD&A was missing or stood under `"II-2"`. Now a heading with the title of the item of that number in the other part belongs to that part, in HTML and in plain text, where the title may stand on the line below the number. The same holds for a missing `PART II` heading. Of 40 10-Qs of November 2026, 6 were like that (JPMorgan Chase, Duke Energy, Consolidated Edison among them) and have their MD&A now, between 61,000 and 619,000 characters. Of 400 10-Qs of 1996 to 2010, 106 change: the MD&A is found in 80 filings in which it had under 200 characters, and lost in none. **`"II-2"`, `"II-3"` and `"II-4"` of such filings are no longer the items of Part I, and `"I-4"` no longer has the text of the whole filing.**
- The MD&A of a plain-text 10-Q is found when its heading in the body is the title alone, `MANAGEMENT'S DISCUSSION AND ANALYSIS OF` / `FINANCIAL CONDITION AND RESULTS OF OPERATIONS`, and `Item 2.` stands only in the table of contents, as in many 10-Qs of the 1990s. Before, `"I-2"` was the entry of the contents, a page number. Of 408 10-Qs of 1996 to 2010, 52 had an MD&A of under 200 characters; 34 of them have it now, between 3,900 and 59,000 characters, and no item is lost. The title line must stand after the `Item 2.` of the contents, be no entry of a table of contents itself and have 1,500 characters below it. In six of these filings `"II-6"` is the list of exhibits now, not everything from the table of contents on.
- Item 1 of a 10-K is found in more filings. Of 45 10-Ks of 2004 to 2010 in which `e/items` had no Item 1, or only its entry in the table of contents, 37 have it now. In 1,350 random 10-Ks of 1996 to 2010, 94 items are found that were missing, and in 2,638 plain-text filings another 30; no item is lost. The cases:
  - A letter for the number: `Item I. Business`, `ITEM l. BUSINESS` (11 of the 45; common in plain-text filings).
  - `Item. 1 Business` and `Item No. 1 Business`.
  - The part in the same line or cell: `PART I, Item 1. Business`, `Part I–Item 1 Business`.
  - A heading that is only bold text after a line break (`<br><b>ITEM 1. BUSINESS.</b><br>`), without an element of its own around it.
  - `Item` and the number in two table cells, and a heading with an anchor inside the word (`I<a name="..."></a>TEM 1.`).
  - No heading for Item 1 at all, only `PART I`, then `BUSINESS` or the text itself: the item begins at the PART I heading when Item 1A, 1B or 2 follows. The title is `"Business"` when the filing says so, else `""`.
  - A page header `Item 1. BUSINESS (Continued)` whose `(Continued)` is on the next line of the source was taken for the heading, so that the item had only its last page.
  - A paragraph that begins with a list of items (`Item 1A, “Risk Factors,” and Item 2, “Properties,” includes ...`) is no heading.
  - One heading over two items, `Item 1. Description of Business and` / `Item 1A. Risk Factors`: the section is under the first item, as for `Items 1 and 2.` Before, Item 1 was empty.
  - In plain-text filings, a line that ends in `within` or `into` does not let the `Item 7 ...` on the next line count as a heading.
- The title of an item that runs over two lines is whole, and its second line is no longer the first line of the text: `ITEM 7. MANAGEMENT'S DISCUSSION AND ANALYSIS OF FINANCIAL CONDITION AND RESULTS` / `OF OPERATIONS`. In 2,617 plain-text 10-Ks and 10-Qs of 1996 to 2006, 2,168 items of 1,596 filings began with such a line (`OF OPERATIONS`, `MATTERS`, `AND FINANCIAL DISCLOSURE`); in 680 other filings, current ones among them, 111 items did. The line must go on with the next words of the full title of an item, so a subheading such as `RESULTS OF OPERATIONS` stays in the text. **`:title` and the beginning of `:text` of these items change.**
- A 10-K whose headings are the titles of the items alone, `BUSINESS`, `RISK FACTORS`, `PROPERTIES`, without `Item` and a number, has its items (First M&F and U.S. Home Systems, 10-Ks for 2008). Before, `e/items` gave nothing, or the entries of the table of contents. These headings only count when the filing has no item headings outside its contents, at least five of them follow each other in the order of the form, and half of the sections have text.
- Headings that name the item behind the title, `Risk Factors (Item 1A)`, are read when the filing has no others (Fifth Third's 10-Q: all eleven items, before none).
- The items of Form 8-K in a 10-K's list of the reports filed, `Item 5. Other Events` or `Item 7. Financial Statements and Exhibits`, no longer end Item 14 there, and are not taken for the item of that number, when the 10-K has a heading of its own for it. In one 10-K405 of 2001, Item 14 had 2,989 characters instead of 176,564 (8 of 2,404 plain-text 10-Ks of 1996 to 2006).
- A page without the `<html>` and `<body>` tags is read as HTML when it has HTML tags. Before, `e/items` and `e/tables` took it for plain text and found nothing (5 of the 45 filings above).
- A plain-text filing wrapped in `<html><pre>`, as some filers sent them in the 2000s, is read as plain text by `e/items`. Before, it had no items.
- Reloading `edgar.core` (`(require 'edgar.core :reload)`, or a reload from the editor) keeps the identity, the disk cache setting and the in-memory caches. Before, the identity was gone and the disk cache was off without a word. The registry of `e/unmapped-concepts` survives a reload of `edgar.financials` in the same way.

## [0.5.12] — 2026-12-26

### Changed
- `e/items` and `e/item` return the items of a 10-K under their usual ids also when the filing numbers them in its own way, with `:original-id`, the number in the filing: the MD&A of Choice Hotels' 10-K for 2009 is Item 6 there, and now `"7"` with `:original-id "6"`. Before, `"7"` were its financial statements, and items such as `6A` and `8A` were missing. About one 10-K in a hundred is like that: some use the numbers of Form 10-KSB, others count on without an item they leave out (Item 4 in early 2010). The titles decide, those of the body when the table of contents has other numbers. They must put the MD&A, at least three items or two that belong together (Items 2 and 3 swapped) under other numbers, and the numbers stay when it is not clear which item is which. The numbers that Form 10-K itself had in earlier years (Item 14 for the exhibits or the controls) stay too, as do those of Form 10-Q in a filing that is one, or looks like one, but was filed as a 10-K.

### Fixed
- Headings without a space before the number (`Item7.`) are found. In the 10-K of Harris & Harris for 2008, Item 7 was the entry in the table of contents (111 words instead of 8,587).
- A line that ends in the mark of an enumeration, `those contained in (a) Item 1. Business, (b)`, no longer lets the `Item 7. ...` on the next line of a plain-text filing count as a heading (Curtiss-Wright's 10-K for 1997).
- HTML comments are not text: some filings had `EFPlaceholder` as the title of their items (Continental Airlines' 10-K for 2009), and comments in table cells were in the values of `e/tables`.
- An element around a table of contents is not taken for the heading of Item 1, whose text then began in the contents.
- `:former-names` of `e/company-metadata` has the dates of each name, `{:name "APPLE COMPUTER INC" :from "1994-01-26" :to "2007-01-04"}`. Before, it had a `:date` that was always nil.
- Interrupting a request (in the REPL, or by cancelling a future) ends it. Before, the interrupt counted as a connection error, and the request was sent up to three more times.
- In a 10-KSB without item headings, `e/items` looks for the pages of the MD&A at Item 6, as in that form, and not at Item 7. The items for which the index gives a single page are no longer missing then.

## [0.5.11] — 2026-12-26

### Breaking
- An unknown option throws instead of being ignored, with a suggestion for a misspelled one: `(e/income "AAPL" :asof "2015-01-01")` returned today's data without a word, and now fails with `:asof ["should be spelled :as-of"]`. This holds for every function of `edgar.api` and for `download-filings!`, `download-batch!`, `download-index!`, `batch-extract!` and `compare-to-benchmark`. An option that a function never used is unknown to it as well, such as `:industry` for `e/balance` or `:concepts` for `e/financials`.
- Income statements throw when the SIC code of the company cannot be read. Before, the company was taken for an industrial one, and a bank lost most of its line items; `:industry` avoids the lookup.
- With FSDS enabled, `:view :compustat` throws (`:type :edgar.financials/fsds-lookup-failed`) when a lookup fails, for example without a connection. Before, it returned the values that it gives without FSDS.

### Added
- `e/panel` reports the companies it leaves out (unknown ticker, no XBRL facts, HTTP error): a warning on `*err*` names them, and `(:failed (meta panel))` has a `{:ticker :type :status :message}` map for each. Before, they were missing without a sign. A missing identity throws.
- A warning when the SEC has no FSDS file for a quarter (yet), so that its 10-Ks are reclassified without FSDS.
- `edgar.core/*read-timeout-ms*` (30 s until the SEC begins its answer, then a retry) and `edgar.core/*transfer-timeout-ms*` (10 min for a whole request). Before, a server that did not answer blocked the caller for good.
- An MD&A that is only a reference to another place of the filing itself has the text from there: "attached as part of Appendix B", "included at pages F-1 through F-9 of this Annual Report". The item has `:method :same-document` and the `:reference`. The same when it names the annual report, but the text is at the end of the 10-K. Of 1,320 random 10-Ks of 1996 to 2010, 16 MD&As now have their text.
- `:refers-to :same-document` marks the other items of that kind, mostly Item 8 ("See page F-1"), and an MD&A that is not found. **Code that drops every item with `:refers-to` now drops these as well**; their `:text` was only the reference before, too.

### Changed
- `:remove-tables? true` keeps table rows that hold sentences: paragraphs of filings that set whole pages as tables, list entries with a bullet in a cell of its own, and notes below a table. Rows with figures and lists of exhibits are left out as before. In 1,320 random 10-Ks, 87 instead of 240 HTML items of more than 200 words lose over 90% of them; the MD&A of Citizens Financial Services' 10-K for 2002 has 5,459 words instead of 11.

### Fixed
- `:refers-to` also recognizes "our 2008 Financial Report" (Pfizer, Wyeth) and "Stockholders Report" as the annual report, a long MD&A that begins by saying that the information is incorporated by reference (Procter & Gamble), and, in plain text, an index with columns of pages for the 10-K, the annual report and the proxy statement (Zions).
- `:exhibit-13? true` began some sections in the wrong place: at a sentence that starts with "Management's Discussion and Analysis", in a table of contents without page numbers, in the "Financial Review" of a letter to shareholders although the contents name an MD&A, or in the middle of the section when the reference names a single page of it. An MD&A without a heading of its own is now found by the pages that the reference names. When fewer than 200 words are left, the item keeps its reference and mark.
- The list of links under "QuickLinks" that some filing software adds at the end of an HTML filing was taken for headings: it could replace the sections of several items (Items 1, 5, 10 and 15 of Aames Financial's 10-K for 2003), and was part of the last item.
- In plain-text filings, a mention such as "described in Part I -" / "Item 1 ..." no longer ends the section around it, nor does a sentence that begins with an item and its title ("Item 6--Selected Financial Data and Notes 18 and 19 to our Consolidated Financial Statements further discuss ..."). The MD&A of Mission West's 10-K for 2003 had 53 words instead of 14,576.
- Statements and `e/panel` read the facts of amendments: `:form "10-K"` takes those of 10-K/As too, and `"10-Q"` those of 10-Q/As. Before, a restatement only counted once the next 10-K repeated it, so that `:as-of` gave values that were already known to be wrong: Apple restated its revenue for fiscal 2009 from 36.5 to 42.9 billion in a 10-K/A of 2010-01-25, but `(e/income "AAPL" :as-of "2010-02-01")` still had the old value. Values without `:as-of` change as well where an amendment is the last word. Among 100 firms with amended facts, 44 have other or additional values in their annual statements and 60 in their quarterly ones; no value was lost. `:view :compustat` keeps the first-reported values of the 10-K itself for annual statements, which are unchanged. `e/facts` still takes `:form` literally, and `:form "10-K/A"` gives only amendments.
- Revenue is no longer only a part of revenue, or zero, when a filer uses the preferred tag for that and another one for the total: U-Haul's for fiscal 2025 was 0.8 billion (contracts with customers, without the rentals) instead of 5.8, Green Plains' 0.2 instead of 2.1, and Cooper-Standard's for 2023 was 0 instead of 2.8. The value is now checked against the other revenue tags, gross profit, cost and operating income, in 10-K and 10-Q statements and every view but `:as-reported`. When every tag is below gross profit, there is no `"Revenue"` row (`:standardized` and `:compustat` then derive it from gross profit and cost). Chains passed as `:concepts` are taken as they are. Revenue changes for 19 of 359 non-financial firms and 6 of 40 REITs.
- `:view :compustat` keeps the first-reported 10-K value of revenue, pre-tax income and operating cash flow also when the next 10-K restates it under another tag. Before, the restatement won if its tag comes first in the chain: Microsoft's revenue for fiscal 2017 was 96.6 billion (the 10-K of 2018, under ASC 606) instead of 90.0, and Procter & Gamble's for fiscal 2013 was 29.2 billion instead of 84.2. Line items whose tags differ in scope, such as net income with and without noncontrolling interests, are still chosen by the order of the chain.
- The rate limiter let up to 19 requests through in the first second; the SEC allows 10. It now spaces requests evenly, at 9 per second.
- The in-memory caches are bounded by size, not only by the number of entries: each holds responses of up to a sixteenth of the maximum heap in all. The facts of 256 large companies would have taken more than 4 GB. A run over many companies therefore fetches the earlier ones again; enable the disk cache for that.
- An FSDS download that is interrupted no longer leaves an incomplete zip file that later calls take for the quarter's file.

## [0.5.10] — 2026-12-26

### Added
- `e/items` reads HTML filings without item headings, whose cross-reference index only gives the pages of each item (`Item 7. Management's Discussion and Analysis 18-49`, `See "Risk Factors" at pages 21 through 24`), as those of Intel, GE, Citigroup (whose index does not even write "Item") and several banks do. Such an item now has the text of its pages; before, its `:text` was the entry of the index: the MD&A of Intel's 10-K for 2025 had 126 characters instead of 120,000. The same for an item that has a heading but only says on which pages it is found, like the MD&A of JPMorgan's 10-K for 2008 (446,000 characters). The section begins at its heading when that is on the first page, and ends at the heading of the next item when that is on the last one; else it begins or ends with the page. These items have `:method :cross-reference-index`, with the `:pages` and the `:index-entry` they come from. With `:remove-tables? true` they are no longer missing. What an item is to be read "in conjunction with" is left out. An entry stays as it is when its pages are those of another document (an annual report in an exhibit), when the headings do not confirm the page numbers, and when the index only gives first pages, so that the end is not known.
- `e/items` and `e/item` mark an item whose text is in another document with `:refers-to`: `:annual-report` ("incorporated by reference to pages 18 through 22 of the 1997 Annual Report"), `:proxy` (most Items 10 to 13) or `:exhibit`. Its `:text` is only the reference, which in a comparison of two years looks like a rewrite, or like no change at all; leave such items out with `(remove (comp :refers-to val) items)`. At least half of the words must be in sentences that refer to another document; for the MD&A, a short text that begins with such a sentence is enough. Lists of exhibits are not marked.
- `:exhibit-13? true` for `e/items`, `e/item` and `edgar.extract/batch-extract!` takes the MD&A from the annual report in exhibit 13 when the item refers to it, as in the 10-Ks of IBM, U.S. Bancorp and Wells Fargo. The item then has `:method :exhibit-13`, the `:exhibit` (`"EX-13.1"`) and the `:reference`, and no `:refers-to`. The section ends with the pages that the reference names, when the heading is on the first of them, else where the financial statements begin. If it is not found, the item keeps its reference and its mark. In 10-Ks of 1996 to 2010 with an exhibit 13, it is found for 314 of 337 marked items. Off by default, since it fetches another document.
- `e/item` takes `:remove-tables?`.
- `e/exhibits` and `e/exhibit` work for pre-2001 filings, whose index only lists the complete submission text file: the exhibits are read from that file and named by their place in it (`"0000891618-98-001346.txt#4"`), which `e/filing-document` understands.

### Fixed
- For the same filings, `e/html`, `e/text`, `e/items` and `e/tables` read the whole submission, exhibits included; now only its first document, the filing itself. The last item had all exhibits in it: Item 14 of LSI Logic's 10-K for 1997 had 40,319 words instead of 2,213. `e/save!` still saves the submission.

## [0.5.9] — 2026-12-25

### Fixed
- In plain-text filings, `e/items` took a mention of an item for its heading when the mention begins a line within a sentence (`see` at the end of a line, `Item 6 (Selected Financial Data), and` on the next). The section around it then ended there, and a mention after the real section replaced it: an Item 5 had 122,583 characters instead of 2,374. Such a line is no longer a heading when the line right above it stops in the middle of a sentence. The same for `Part II` in a 10-Q, also in `Part II of this report`. In 2,617 real plain-text filings (10-K and 10-Q, 1996 to 2010) this changes 499 of 36,056 items, in 294 filings; the 7 items no longer found were mentions, not sections. Of Items 1, 1A and 7, 7 instead of 137 now end in the middle of a sentence.
- A line such as `Item 7` or `Item 5. Other Events` in the list of 8-K reports at the end of a 10-K, in an exhibit or in a table (`Income before extraordinary` / `item 2,239,792`) replaced the section of that number, because the last heading of an item counts. Such a heading is now left out when it has another title, stands after items that come later, and an earlier one stands where the item belongs. An Item 7 had 168,098 characters from the end of the filing instead of its 72,675. This changes about 1.5% of plain-text filings of 1996 to 2006 and a few HTML ones; a second `Item 8` with the financial statements still counts.

## [0.5.8] — 2026-12-25

### Changed
- The text of HTML filings keeps its paragraphs, in `e/text` and in the `:text` of `e/items` and `e/item`: a blank line between paragraphs, headings, list entries and other block elements, a line break for `<br>` and between table rows, a space between table cells. White space in the source counts as one space, except in `<pre>`, and non-breaking spaces are ordinary ones. Before, `e/items` put a single space between any two pieces of text and kept blank lines of the source, and `e/text` was one line in which neighbouring paragraphs could stick together. Code that relies on the old white space needs a look. In a check on 532 real filings (10-K and 10-Q, 1996 to 2009) every item has the same text as before, apart from white space and the fixes below.
- `e/text` of a plain-text filing keeps its lines, without the SGML tags (`<PAGE>`, `<TABLE>`, `<S>`, `<C>`). Before, it was read as HTML and came out as one line.
- `:remove-tables? true` also works on plain-text filings: it leaves out the `<TABLE>` blocks. Before, it had no effect there.
- The heading of the next part (`PART II`, `PART II - OTHER INFORMATION`) is no longer the end of the last item of a part.
- A sentence that runs over a page of an HTML filing is in one piece again, in `e/text` and `e/items`: the page number, the `Table of Contents` link and the page header that stood in the middle of it now follow it. The second half must begin with a lower-case word, or, after a word that ends no sentence (`of the`), with a name or an amount; nothing is left out. Two halves with nothing between them are one paragraph again, which also helps with filings that make a paragraph of every printed line.
- jsoup, the HTML parser under hickory, is now 1.18.3 instead of 1.9.2 of 2016.

### Fixed
- `e/items` took a mention of an item within a sentence for its heading when the mention is an element of its own (`see <span>Item 1</span>. Business`), as in recent filings of Pfizer, Walmart, Chevron and Quest Diagnostics. Sections were then empty, cut off at the mention, or those of another item: Walmart's MD&A had 2,971 characters instead of 58,089, Pfizer's Business section none. The same for a `Part II` within a sentence in a 10-Q, which put the items after it in the wrong part.
- `Item 1119 of Regulation AB` or `Item 405 of Regulation S-K` at the start of a paragraph counted as item 11 or 40 and ended the section, or replaced the real item 11. `<span>Item 1</span><span>6. Form 10-K Summary</span>` counted as item 1.
- A short section on the line or in the element of its heading was part of the title, and its text empty: `Unresolved Staff Comments. None`, `Legal Proceedings - Not applicable`, or the section of an 8-K. The title now ends where it should, and the rest is the `:text`; so are notes and pages in a cross-reference index (`Executive Compensation (Note 2)`, `Properties..... 12`).
- The heading was repeated at the start of the `:text` when heading and section share an element.
- When a note stands between an empty page header (`Item 1`) and the heading itself, the text begins after the heading (Microsoft's 10-K began with the note on forward-looking statements).
- `[Reserved]` in the paragraph after `Item 6.` is the title. Two words of a title are no longer glued together at a `<br>`, and titles of earlier years, such as `Submission of Matters to a Vote of Security Holders`, are completed too.
- `e/items` returned nothing for filings that write a thin or other special space after `Item` (`Item&#8201;5.02`), among them recent 8-Ks of Microsoft, JPMorgan and Intel.
- Characters written as Windows-1252 codes, such as `&#146;` for an apostrophe, came out as invisible control characters (U+0080 to U+009F) in `e/text`, `e/items` and, dashes excepted, `e/tables`. They are now the quotes, dashes, bullets and signs they stand for. About three in four HTML 10-Ks of 2009 have some.
- `e/tables` gave a euro sign written that way a column of its own; it now joins its number, as `$` does.
- Item titles that were blank or cut off are complete: the heading may be split over several elements (`<span>Item 1A.</span><span>Risk Factors.</span>`) or lines, in plain-text filings too, or follow an empty page header (`Item 1A`). The missing words were at the start of the `:text`, or lost. In 491 real filings this completes 891 of 8,009 titles; the items found are the same.
- Item titles no longer begin with a dash (`Item 1 &#151; Business`, `Item 4. — Controls`), and are no longer only that dash when the title is on the next line.
- Words with a tag inside were split (`<font>O</font>ur` was `O ur`), and punctuation after one was set apart (`first , best`). Raised numbers and fractions still keep a space, so `9<sup>5</sup>/<sub>8</sub>%` is `9 5/8%`.
- HTML comments, such as page-break marks left by filing software, are no longer part of the text.
- A few paragraphs next to malformed tables appeared at the end of the document, and so in the wrong item.

## [0.5.7] — 2026-12-25

### Fixed
- `e/items` returned only the last page of a section when its heading is repeated on every page, with or without `(Continued)`: the last heading of an item won. The section now begins at the first of them. In a check of old against new on real filings, this and the next fix changed 22 of 345 random 10-Ks of 2008 and 2009, and 38 of 209 plain-text 10-Ks of 1996 to 2006; no item went missing.
- A second `Item 1. Financial Statements` in the financial statements of a 10-K, taken over from the 10-Q, no longer replaces the Business section. In general, a heading with the title of another item gives way when the item has a heading of its own.

### Changed
- `e/items` is much faster on filings with deeply nested HTML (some that took 15 to 25 seconds after parsing now take 1 to 6), because looking for headings no longer builds the whole text of every element.

## [0.5.6] — 2026-12-22

### Fixed
- `e/items` with `:remove-tables? true` lost items whose heading is set as a small layout table (`Item 1.` in one cell, `Business` in the next), which many filings of the 2000s do: the headings were removed along with the data tables. Items were then missing, or ran on to the end of the filing when only the headings after them were lost. Headings are now looked for in the whole document, and tables are left out of the text afterwards. In 452 10-Ks of early 2009 for which 0.5.5 found no Item 1 in this mode, 373 now give one that ends at the next item; most of the rest are securitization trusts without a business section. 10-Q items gain likewise, since `PART I`/`PART II` headings set as tables count again.
- The title of a heading set as a table was empty and its words began the `:text`; now they are the `:title`. This also applies without `:remove-tables?`.
- Combined headings are recognized: `Items 1 and 2. Business and Properties`, common among oil and gas companies, is returned under its first item (`"1"`). In plain-text filings too.
- `Item 1.A.` and `Item 1(A)` are item 1A. They were read as item 1 and replaced the Business section.
- A cross-reference index or a table of exhibits (`Item 3. Articles of Incorporation`) after the last section no longer replaces the real headings.
- Headings in `<h5>`, `<h6>` and `<th>` are found, and an en dash after the item number is not part of the title.

## [0.5.5] — 2026-10-31

### Fixed
- `e/tables` folded an all-text first data row into the column names when it sat under a colspan'd header, losing the row: the splitting row folded whenever nothing in it parsed as a number, which also matched director/signature-style grids (`Director | John | Smith` under a spanned `Name` header became columns `"Name John"`/`"Name Smith"`). A non-numeric splitting row now folds only when it is also label-less; rows with text under the first header range always stay data.
- `e/tables` silently dropped a column when a rowspan from a discarded sparse row occupied part of the header row: grid positions not covered by any header-cell span got no logical column, so the data under them vanished (typically the label column). Uncovered positions — before, between or past the header's spans — now each become their own column.

## [0.5.4] — 2026-10-31

### Added
- `e/tables` reports each number's unit and scale from the filing's own iXBRL tagging: a numeric column whose cells all carry the same `ix:nonFraction` unit and scale gets `{:unit :scale}` column metadata — `(meta (ds/column d "…2026"))` ⇒ `{:unit "USD" :scale 6 …}` is USD in millions (displayed value × 10^scale; `"pure"` with scale −2 is a percentage). Unit refs are resolved through the document's `xbrli:unit` definitions to the same spelling as `e/facts` units (`"USD"`, `"shares"`, `"USD/shares"`). Columns that mix units (income-statement columns holding both totals and per-share lines) and untagged (pre-iXBRL) filings carry no metadata rather than a wrong one.

### Fixed
- `e/tables` left label-less note rows under one header cell — a lone `"(unaudited)"` or `"September 30, 2026"` — in the data, which kept that column string-typed; such leading rows now fold into the column name (`"As of September 30, 2026 (unaudited)"`). A side effect is that `:min-rows` now counts only true data rows: a table whose only other row was such a note needs `:min-rows 1` to be returned.

## [0.5.3] — 2026-10-31

### Fixed
- `e/tables` merged paired amount + "% of revenues" columns into one, fabricating numbers: a header range was split at the cells of the *first* data row holding two or more values under it (typically the year row), so when the real data rows held four (an amount + % pair per year), each pair was space-joined (`"$48,758 48%"`) and the joined text could even parse (`"67,681 53"` → `6768153`, indistinguishable from a real figure). Splitting is now driven by the rows with the *most* values in the range, with each boundary placed between the i-th and (i+1)-th cell of every such row (GOOGL 10-Q revenues by geography: one amount and one % column per year). Two defenses in depth: `parse-number` returns nil for two space-joined tokens (interior whitespace that is not three-digit grouping), and sub-header rows below the header row — period dates, years, `"Amount"`/`"Rate"` labels — are folded into the column names instead of leaking into the data (previously only a single sub-header row that split the header was folded). Folding also fixes mixed column types within one table: `"September 30,"`/year rows left in the data kept some year columns as strings (`"$56,567"`) while others coerced to numbers.

- FSDS look-ahead bias: `annual-filing-context` picked the quarter's **latest** 10-K regardless of the requested filing date, so when a company filed two 10-Ks in one quarter, a point-in-time lookup dated between them returned the later filing's values labeled with the earlier date. The lookup now keeps only submissions filed on or before the requested date (`submission-row` gains an `:as-of` option), and the session context cache is keyed by the date instead of the quarter.
- Wide statements silently mixed currencies: the pivot grouped on [end line-item] without `:unit`, so a line item reported in two currencies collapsed into one unlabeled cell (one currency supplying the plain value, the other its `(Q)` value). A line item with more than one unit now gets one column per unit, labeled `"<line-item> (<unit>)"`; single-unit line items are unchanged.
- `:include-amends? true` with `:form` returned no amendments: the exact form filter ran after the amendment filter, so `(e/filings … :form "10-K" :include-amends? true)` still excluded `"10-K/A"`. The form's amendments now match too; an amendment `:form` and listings without `:form` behave as before.
- Resuming bulk downloads with `:download-all? true :skip-existing? true` skipped a filing when its **primary document** existed, leaving missing attachments missing forever. The skip check now requires every document in the filing's index to exist on disk.

### Changed
- `e/filings` docstring and README state that filing-map keys are EDGAR's own camelCase field names (`:filingDate`, `:accessionNumber`, …) passed through as keywords, with no kebab-case aliases.

## [0.5.2] — 2026-10-20

`:view :compustat` gets substantially closer to Compustat.

### Breaking
- 10-K statements under `:view :compustat` keep each value as **first reported** (by the fiscal year's own 10-K) instead of the latest restatement — empirically how Compustat's annual items behave. Applies to all three statements, including cash flow and the bank/insurance/REIT income statements, which therefore no longer equal `:standardized`. Other views and 10-Q statements are unchanged.
- `"Revenue (Compustat)"` is emitted for every filer (the revenue line when no excise netting applies), not only for excise filers; the `:gross-profit` rule is gone (`:gross-profit-net-revenue` always applies).
- The ruleset `:fsds` spec replaces `:da-marker`/`:da-tags` with `:markers`, a vector of `{:label :tags :on-income-statement}`.

### Added
- Reclassification engine: `[:max ...]` formula operator, `[:at-least formula b ratio]` guard, and `:aux {:concepts [...]}` — individual XBRL concepts as rule operands, labeled with their concept name.
- Income rules: `:dp-largest-tag` (the largest combined D&A tag when the filer tags several — the smaller is typically a footnote subset) and a fragment guard on `:dp-components`; `:xsga-rd-off-statement` (with FSDS: R&D disclosed only in the notes is not added to SG&A again — PG, PEP, HON); oil-presentation rules `:cogs-oil-gas`, `:cogs-oil-gas-purchased`, `:xsga-oil-gas`, `:revt-oil-gas` (CVX); `:revt-incl-tax-ex-excise`; `:cogs-total-costs`/`:xopr-total-costs` for filers with neither a cost-of-sales nor an SG&A line (UPS); `:oiadp-bottom-up` for filers without an operating-income line, only when XOPR + DP ties to reported total costs within 2%.

### Fixed
- FSDS placement markers came from every 10-K that reported a period, so a later filing's presentation could flip an earlier year's D&A guard (INTC FY2016); markers now come from the period's own 10-K only, while extension operands still fall back to later filings.
- The FSDS extension patterns were unanchored and also matched stock-compensation tags (`StockBasedCompensationExpenseAssociatedWithFulfillmentExpense`), so AMZN's fulfillment and technology operands depended on row order.

## [0.5.1] — 2026-10-20

Several changes below break existing callers; they are listed under **Breaking**. Annual `:view :compustat` values are unchanged (old vs new code compared on 14 tickers, including a point-in-time `:as-of` run).

### Breaking
- `e/tables` (and `edgar.tables/extract-tables`) take `:n` instead of `:nth` to pick one table — the same option name as `e/filing`.
- The `:future` alias is removed from `deps.edn` (parked `next.jdbc`/`honeysql`/`sqlite-jdbc`/`datajure` dependencies that no code used).
- Schedule 13D/G maps: `:type` → `:types` and `:rule` → `:rules`, always vectors (`[]` when absent) — filings list several (`:types ["IA" "PN"]`).
- The truncated `"SCHEDULE"` form-type dispatch is removed (it only served maps from before multi-word form types were captured in 0.4.1).
- `e/tables` output: colspan/rowspan grids collapse to one column per header cell (values are no longer repeated across spanned columns), all-blank columns are dropped, `"$"`/`"%"`/`")"` fragment cells merge into their number, a sub-header row is folded into the column names (`"2025 Amount (in millions)"`), and `"—"`/`"–"`/`"-"` read as nil so such columns still type as numbers. Number parsing is stricter.
- XBRL facts keep the full unit: per-share facts have `:unit "USD/shares"` (was `"shares"`).
- Fixed column order: facts datasets (`:taxonomy :concept :label :description :unit :start :end :val :accn :fy :fp :form :filed :frame`), long statement output, wide statement output (`:end`, then line items in chain order, identity targets, rule targets, each followed by its `(Q)`/`(LTM)` columns), and `e/pivot` (`:ticker :end`, then concepts alphabetically).
- `e/pivot` drops 10-K 3/6/9-month footnote windows (annual rows only).
- `:standardized` `"Total Liabilities"` and `"Non-Current Liabilities"` derived as L&E − Total Equity also subtract redeemable NCI and redeemable preferred stock (mezzanine). DIS FY2023: 101.6B → 92.6B.
- 10-K `:view :compustat` no longer reclassifies the 3/6/9-month footnote windows (they mixed rule regimes; rows tagged `:rule :oiadp` were plain operating income).
- Derived (`:method :derived`) and reclassified rows no longer inherit the first operand's `:label :description :taxonomy :accn :fy :fp :frame`; `:concept` is nil and `:filed` is the latest operand's filing date.
- `e/unmapped-concepts` `:count` is the number of distinct companies, and concepts of every built-in chain (all statements and industries) count as mapped — `e/income` no longer logs balance-sheet and cash-flow concepts as unmapped.
- Balance sheet with `:form "10-Q"` no longer carries all-nil `:duration-months`/`:val-q`/`:val-ltm` columns or `"(Q)"`/`"(LTM)"` wide columns.
- Filing maps from `e/filings` have `:url nil` for pre-2001 filings (blank primary document); it was the folder URL.
- `e/filing-by-accession`: only 403/404 become `::not-found`; other failures (5xx, transport errors) propagate unchanged.
- `e/daily-filings` throws when the SEC refuses access (blocked or missing User-Agent) instead of returning an empty day.
- Every filing-content function (`e/html`, `e/text`, `e/items`, `e/item`, `e/obj`, `e/save!`, `e/save-all!`, `e/filing-index`, `e/doc-url`, `e/filing-document`, `e/exhibits`, `e/exhibit`, `e/xbrl-docs`, `e/tables`) validates its filing map (`:cik` and `:accessionNumber` required) and throws `::edgar.schema/invalid-args`; `e/daily-filings`, `e/latest-effective-filing`, `e/filings-dataset` and `e/concepts` validate too.
- `edgar.extract/batch-extract!` result key `:accession-no` → `:accession-number` (as in `download-filings!`).
- Removed `edgar.filings/get-quarterly-index-by-form` (use the `:form` option of `get-quarterly-index`, or `e/quarterly-index`) and `edgar.dataset/cross-sectional-dataset`, `filter-form`, `add-market-cap-rank` (use `e/frame` for cross sections).
- `edgar.schema/PositiveInt` renamed `NonNegInt` (it always meant ≥ 0).
- `examples/compustat_validation.clj`: `validate-annual` returns `:cash-flow` (was `:cashflow`); GS and MS left its `banks` set (SIC 6211 routes to the standard chains).

### Added
- `e/quarterly-index` (`year quarter & :form`) — every filing in an EDGAR quarterly master index; previously only reachable as `edgar.filings/get-quarterly-index`.
- `e/ticker` — CIK → ticker (primary share class).
- Item lists for 10-K405, 10-KT, 10-KT405 (10-K items), 10-QT, 10-QSB (10-Q items), and 10-KSB/10-KSB40 (MD&A = Item 6, controls = Item 8A); amendments follow their base form. A JNJ 10-K405 now yields 15 items (was `{}`).
- `e/xbrl-docs` includes the instance the SEC extracts from an inline-XBRL document (`*_htm.xml`, `:type "XML"`).
- Company addresses carry `:country` and `:country-code` (foreign filers had no country).
- `edgar.core` helpers `unpad-cik`, `dashed-accession`, `archive-url`, `url-encode`.

### Fixed
- `e/search-filings` ignored a one-sided date range (EFTS needs both bounds); the missing bound is now 2001-01-01 or today. `:forms ["8-K"]` also matches 8-K/A (EFTS behaviour, now documented).
- Pre-2001 filings whose index lists only the complete submission text file: `e/html`, `e/text`, `e/items`, `e/tables` and `e/save!` returned nil or `{}`; the primary document now falls back to the `.txt` (AAPL's 1994 10-K yields items 1–14).
- `e/filings` with `:start-date` fetched every older submissions chunk (71 for JPM); the date-descending seq now stops at the start date.
- `e/latest-effective-filing` walked the full filing history when no amendment existed; it now stops at the latest original.
- `download-filings!`: a failing chunk fetch mid-list replaced the completed results with one error; the filing list is realised before any download.
- Glued all-caps headings (`ITEM 1BUSINESS`, `ITEM 2PROPERTIES`) parsed as items 1B and 2P.
- 13F `:holdings` columns came out in hash order; 13G filings spelling `issuerCusip` left `:cusip` nil.
- A plain-text SGML filing containing `<TABLE>` was parsed as HTML.
- 10-Q `:val-ltm` and derived Q4 for reclassified items were overwritten by 10-K 3-month footnote rows (PG `"OIADP (Compustat)"` LTM 6.2B → 15.6B).
- `:view :as-reported :shape :wide` put every concept in one nil column.
- `:val-ltm` was nil in every Q2/Q3 for 12/12/12/16-week fiscal calendars (COST); quarters now chain by adjacency.
- `e/financials` fetched the company facts three times.
- Reclassification: a formula whose operands are all optional and absent emitted a 0 row.
- FSDS files are read as UTF-8 (the streaming reader used ISO-8859-1); a missing FSDS quarter is detected by HTTP status rather than the error message.
- `(edgar.financials/get-financials t :view nil)` threw; a nil view means `:normalized`.

### Changed
- `edgar.api` loads the form parsers itself: `e/obj` parses Forms 3/4/5, 13F and Schedules 13D/G without `(require '[edgar.forms])`.
- New internal namespace `edgar.util` (date parsing, window arithmetic, restatement dedup, column-ordered datasets).
- `deps.edn` declares `org.clojure/clojure` 1.12.2 (the pom listed no Clojure dependency); the build's `jar` task cleans `target/` first.
- Docstrings corrected: `e/html` (XML and plain-text documents), `e/exhibit` (exact `:type` match — ask for `"EX-21.1"`), `e/exhibits`, `e/xbrl-docs`, `e/frame` (`:start`), `e/daily-filings` (`:cik` is the first listed filer — filter on `:filers`), `:remove-tables?` (drops every table), `e/income`/`e/cashflow` (`:as-reported` has no derived columns), `"XRD (Compustat)"` (only the extension-tag variant needs FSDS).

## [0.5.0] — 2026-10-15

Several changes below break existing callers; they are marked **Breaking**.

### Changed
- **Breaking: every returned CIK is a zero-padded 10-digit string** — including `e/filing-by-accession`'s `:cik` and `:filers` (0.4.2 returned them unpadded) and the `:cik` of quarterly-index rows. Integer CIKs are accepted everywhere (`(e/cik 320193)`), share-class dots resolve (`"BRK.B"` = `"BRK-B"`), and CIK → ticker returns the primary share class (`GOOGL`, `BRK-B`) instead of an arbitrary one.
- **Breaking: `e/search` matches current entity names** through the EDGAR company-name index (the typeahead behind the SEC's company search box) and returns `{:cik :name :tickers}`, best match first, at most 10 results. It previously ran a full-text search and returned `{:entity-name :cik :location :inc-states}` built from filing hits.
- **Breaking: `e/daily-filings` reads the EDGAR daily master index.** The result is complete, one map per filing: `{:accessionNumber :form :filingDate :cik :companyName :filers}`, where `:filers` lists every filer as `{:cik :name}`. The previous full-text-search implementation returned one entry per indexed document and stopped at 10,000. `:form` is an exact match (`"8-K"` no longer includes `"8-K/A"`). Weekends, holidays, future dates, and the current day before the SEC publishes its index (around 10 pm ET) return an empty seq. `:periodOfReport` and `:items` are removed — filter 8-Ks by item with `e/search-filings`, whose hits carry `:items`.
- **Breaking: `e/search-filings` returns one map per filing** (a filing whose exhibits also matched used to appear several times): the raw search source map plus `:accessionNumber :cik :form :filingDate :companyName :document :url`, so hits work directly with `e/html`, `e/text`, `e/filing-by-accession`.
- **Breaking: Forms 3/4/5 `:date-of-change` is renamed `:date-of-original-submission`** — it always held the XML `dateOfOriginalSubmission`.
- **Breaking: amendments are saved under `10-K_A/`** instead of a nested `10-K/A/` directory (`e/save!`, `e/save-all!`, `download-filings!`).
- **Breaking: `e/pivot` output changed** — panel input keeps every company (rows keyed by `[ticker end]`, with a `:ticker` column), each cell prefers the longest window and then the latest `:filed`, and units are never mixed: a concept reported in several units gets one `"<concept> (<unit>)"` column per unit.
- **Breaking: `"Other Operating Expense"` no longer contains `OtherOperatingIncomeExpenseNet`** (income-signed, unlike `OtherCostAndExpenseOperating`); it is its own line item, `"Other Operating Income (Expense), Net"`.
- `(e/filing t :form "10-K/A")` and `(e/filings t :form "10-K/A")` return the amendments themselves without `:include-amends? true`.
- `e/tables`: `:min-rows` alone governs the row minimum (`:min-rows 1` keeps single-row tables).
- Disk cache: the full-index and daily-index files use the 24-hour JSON TTL instead of the 30-day document TTL. Quarterly index downloads (30–60 MB) bypass the in-memory cache, and `download-index!` writes the fetched bytes without caching them. `edgar.core/edgar-get` gains a `:cache` option (`:all` | `:disk` | `:none`).
- With the FSDS cache enabled, 10-Q queries no longer trigger FSDS downloads: the annual rows they build for Q4/LTM derivation are reclassified without FSDS operands, so Q4 = FY − 9M never mixes an FSDS-assisted fiscal year with a non-FSDS 9-month YTD.
- Reclassification engine: `[:neg x]` operands (negated value; nests with `[:opt]`), and `:lte` / `:ties` guards (`[:ties formula b tol]` passes when a formula ties out to a reported value within a relative tolerance).
- The missing-identity error now points to `e/init!`.
- Form parsers share a new `edgar.forms.xml` helper namespace; XML parsing disables external entities and DTD loading (XXE hardening).
- Test fixtures moved from `resources/fixtures` to `test-resources/fixtures`, so they no longer ship in the jar.

### Fixed
- **10-K `:shape :wide` picked quarterly-footnote rows.** 10-K facts include 3/6/9-month windows sharing the fiscal-year end date, which the wide pivot could take over the annual figure (AAPL FY2018 Net Income showed 14.1B instead of 59.5B). Wide output keeps only the annual windows; long 10-K output keeps every window and carries `:duration-months`.
- **Share counts and per-share amounts were differenced and summed** in `:val-q` / `:val-ltm` (AAPL LTM basic shares about 3× too high). For these units `:val-q` is the reported 3-month value or nil, and `:val-ltm` is nil.
- **`"XSGA (Compustat)"` included the other-operating line** (via the e-commerce fallback, and through the shared `"Other Operating Expense"` chain). Measured against the licensed sample, XSGA fits best without the line whichever way it is tagged, so it is now excluded.
- **`"Special Items (Compustat)"` double counted goodwill impairments** already contained in `AssetImpairmentCharges` (INTC FY2024, PG FY2019, several KO years). A guarded rule drops the separate goodwill operand when it is no larger than the aggregate.
- **`"Gross Profit (Compustat)"` uses excise-netted revenue** (`"Revenue (Compustat)"`) when available; a tie-out rule nets excise from revenue tagged `...ExcludingAssessedTax` that still contains it (MO FY2016–2019). Known gap: MO from FY2020 tags excise as `OtherCostOfOperatingRevenue`, which is not netted.
- Item extraction: 10-K items 1C and 9C no longer overwrite items 1 and 9, and items 1C, 9C, and 16 are recognized. 10-Q extraction (previously `{}`) works, with part-prefixed ids (`"I-2"` = MD&A, `"II-1A"` = Risk Factors). 8-K extraction recognizes every current item (1.01–9.01). Plain-text (pre-2001) filings honor `:only` and recognize headings with punctuation. Known limitations: PART headings are not section boundaries, and 8-K titles are empty when the title sits in a separate HTML element.
- `e/tables` preserves column order for tables with more than 8 columns.
- 13F-HR cover and summary fields now parse on real filings — `:period-of-report` (ISO date), `:report-type`, `:form13f-file-number`, `:table-entry-count`, `:table-value-total`, `:other-managers-count` were always nil; `:form` reflects `13F-HR/A`. New `:amendment-number` and `:amendment-type`. Dollar values are as filed: whole dollars from January 2023, thousands before.
- Forms 3/4/5 relationship flags accept `true`/`false` (they were always false on recent filings). New `:reporting-owners` lists every owner of a joint filing (`:reporting-owner` remains the first).
- `:view :as-reported` honors `:as-of`.
- `e/filing-by-accession` accepts undashed accession numbers as documented.

### Added
- `e/filing-index` — a filing's index: `{:files [{:sequence :name :type :description :size} ...] :formType :filingDate :filers [...]}`.
- Line item `"Other Operating Income (Expense), Net"` (income statement, all views).

### Removed
- **Breaking:** `edgar.forms.form4` (use `edgar.forms`, or `edgar.forms.ownership/parse-ownership-form`).
- **Breaking:** public vars `edgar.filings/get-filing`, `edgar.filings/latest-filing`, and `edgar.core/archives-path` (use `e/filing`).
- The legacy `:columns` + vector-of-vectors branch of the frames parser (the SEC frames API never returns that shape).

## [0.4.2] — 2026-10-15

### Fixed
- **`filing-by-accession` on agent-filed accessions.** The CIK was taken from the accession prefix, which is the *submitter* — for agent-filed filings (Donnelley `0001193125…`, Toppan, …) the agent, whose archive path 404s, so `e/html`, `e/text`, `e/exhibits` and friends failed. `:cik` now comes from the entities on the filing index (Filer, then Subject, Issuer, Reporting, Filed by), falling back to the submitter only when the index lists none.

### Added
- `filing-by-accession` maps and `filing-index` results carry `:filers` — every entity on the filing index as `{:name :role :cik}`.

## [0.4.1] — 2026-08-01

### Fixed
- **Equity reclassification for filers tagging only the including-NCI equity concept**: the SEQ rule's guard could never fire, so SEQ/CEQ included NCI and TEQ double-counted it. New standardized-view identities re-derive parent equity (`Stockholders Equity` = `Total Equity` − `Noncontrolling Interest`) and `Total Liabilities` prefers L&E − `Total Equity`.
- **`"DLC (Compustat)"` no longer double-counts leases already inside a combined current-portion tag** (new `:concept-in` guard op, which fails on identity-derived rows).
- Income `:view :compustat` is **industry-gated**: on bank, insurance and REIT chains, where the rules' operands don't exist, it equals `:standardized`.
- Cross-statement aux rows no longer shadow same-labeled statement rows as rule operands (a REIT's first-class `"D&A"` line beats the cash-flow aux `"D&A"`).
- FSDS: only a 404 marks a quarter as missing — transient failures rethrow and stay retryable. FSDS operands inject only into USD annual windows of 340–380 days, so transition-period fiscal years no longer receive 4-quarter values.
- `e/search-filings` with only `:end-date` returned unfiltered results.
- `download-batch!` no longer aborts the whole batch when one ticker fails to resolve; that ticker gets a `{:status :error}` envelope.
- Disk cache: the key includes the `:raw?` flag (raw and JSON fetches of one URL no longer share an entry); failed tmp-file renames are cleaned up.
- Filing-index parsing no longer truncates multi-word form types (`"SCHEDULE 13D"`, `"SC 13G/A"`, `"S-1 MEF"`).
- `(e/panel [] :as-of ...)` threw instead of returning an empty dataset.
- `e/item` normalizes the item id like `e/items` (`"i 1"` finds Item I-1).
- `core/clear-cache!` also clears the cached ticker maps; the JSON response cache is bounded at 256 entries.
- **`"DLTT (Compustat)"` no longer adds `OtherLongTermDebt`**, typically a component of `LongTermDebtNoncurrent`.
- **`"Special Items (Compustat)"` no longer double-counts impairments** already inside the filer's restructuring concept (`RestructuringCostsAndAssetImpairmentCharges`, `RestructuringSettlementAndImpairmentProvisions`).

### Changed
- `:concepts` is accepted (and Malli-validated) on `e/income` / `e/balance` / `e/cashflow` — previously documented but silently dropped; `e/tables` arguments are Malli-validated too.
- **One formula engine**: standardized-view identities evaluate through `edgar.reclass/eval-formula` and may use `[:opt x]` operands; `edgar.financials/duration-months` is public and the single window classifier.
- Rulesets assert their `:statement` key at load time.
- Removed the unused `:gt` guard op and the `"Fulfillment Expense"` concept chain entry (companyfacts never carries extension tags; the label arrives via FSDS).
- `examples/compustat_validation.clj` gains `validate-balance-reclass` and `annual-balance-compustat-items` for the balance-sheet study.
- Doc corrections: Compustat line items documented with their `" (Compustat)"` suffix; Malli-validation scope and retry behavior described accurately.

## [0.4.0] — 2026-07-31

### Added
- **FSDS-powered reclassification — `(e/enable-fsds!)`** feeds the SEC Financial Statement Data Sets into the income statement's `:view :compustat`: statement placement from `pre.txt` (a filer presenting D&A as its own line keeps `"COGS (Compustat)"` as reported) and extension-tag operands from `num.txt` (AMZN's fulfillment and technology lines feed `"XSGA (Compustat)"` and a new `"XRD (Compustat)"`). Quarter zips download on first use into `~/.edgarjure/fsds` (50–130 MB each, shared across companies; `e/disable-fsds!` turns it off); without the cache the new rules don't fire. New `[:present]` / `[:absent]` guards.
- **OIADP add-backs extended**: In-Process R&D charges join the special items, and nonrecurring asset-sale gains/losses (`"Gain (Loss) on Sale of Assets"`) leave `"OIADP (Compustat)"` by subtraction. No recurrence gate yet — every tagged asset-sale gain or loss is treated as nonrecurring.
- **Compustat balance-sheet reclassification — `:view :compustat` now covers `e/balance`** (`resources/edgar/reclass/compustat-balance.edn`), building each aggregate from the filer's tagged components: `"RE (Compustat)"` (retained earnings incl. AOCI), `"DLTT (Compustat)"`, `"DLC (Compustat)"`, `"RECT (Compustat)"`, `"MIB (Compustat)"` / `"MIBN (Compustat)"` / `"MIBT (Compustat)"`, `"PSTK (Compustat)"`, `"SEQ (Compustat)"` / `"CEQ (Compustat)"` / `"TEQ (Compustat)"` and `"CHE (Compustat)"`. Post-ASC-842 operating lease liabilities count toward DLC/DLTT, as observed in current Compustat data.
- New balance-sheet chains feeding the rules (available in all views): `"AOCI"`, `"Redeemable Noncontrolling Interest"`, `"Redeemable Preferred Stock"`, `"Current Portion of Long-Term Debt"`, `"Short-Term Borrowings"`, `"Finance Lease Liability (Current)"`/`"(Non-Current)"`, `"Capital Lease Obligation (Current)"`/`"(Non-Current)"`, `"Operating Lease Liability (Current)"`/`"(Non-Current)"`, `"Other Long-Term Debt"`, `"Marketable Securities (Current)"`, `"Trading Assets"`, `"Nontrade Receivables"`, `"Income Taxes Receivable"`, `"Notes and Loans Receivable (Current)"`, plus new concepts on existing chains.
- `edgar.fsds` query functions: `find-submissions`, `presentation` (a statement's lines as presented, extension tags included), `statement-placement` (tag → statement codes), `facts-for`.
- Long-name aliases: `e/income-statement`, `e/balance-sheet`, `e/cash-flow`, `e/search-companies`. Passing a single options map (`(e/income "AAPL" {:form "10-Q"})`) and nil from `e/filing` with `:n` out of range are now documented.
- **Clerk tour notebook** — `examples/notebook.clj` walks the library as a live Clerk notebook; new `:clerk` deps alias.
- **Opt-in disk cache** — `(e/enable-disk-cache!)` persists HTTP responses across sessions under `~/.edgarjure/http-cache` (JSON endpoints 24 h, filing documents 30 days; `:dir`, `:ttl-json-ms`, `:ttl-raw-ms`). Companions: `e/disable-disk-cache!`, `e/clear-disk-cache!`, `e/disk-cache-stats`.
- **Schedule 13D/13G parsers** (`edgar.forms.schedule13`) for the structured-XML era (from December 2024: `SCHEDULE 13D`/`SCHEDULE 13G` and `/A`). Both schemas normalize to one shape: issuer with CUSIP, event date, 13G rule, and one entry per reporting person. Legacy `SC 13D`/`SC 13G` fall through to the raw-HTML default.
- **Form 3 and Form 5 parsers** — `edgar.forms.ownership` parses Forms 3, 4, 5 and their `/A` amendments through one parser. Results include `:holdings` alongside `:transactions` and `:nature-of-ownership` on indirect positions; Form 4/A now dispatches too.
- **REIT income statement chains** (`resources/edgar/concepts/reit-income.edn`, verified against SPG, PLD, O, EQR, WELL, AMT): `"Rental Revenue"`, `"Real Estate Revenue"`, `"Tenant Reimbursements"`, `"Property Operating Expense"`, `"Real Estate Taxes"`, `"Ground Rent Expense"`, `"D&A"`, `"Impairment of Real Estate"`, `"Gain on Sale of Real Estate"`. Available via `:industry :reit`.
- Industry routing fix: **SIC 6798 (REITs) now routes to `:reit`** — the previous range (6500–6553) never matched equity REITs.

### Changed
- `"Current Debt"` maps only the combined `DebtCurrent` concept; filers tagging components get it as a derived row (`"Current Portion of Long-Term Debt"` + `"Short-Term Borrowings"`, with single-component fallbacks) instead of a first-match fallback that could pick one component — the component sum Compustat DLC reflects (DLC = DD1 + NP holds throughout the licensed sample).
- `"Short-Term Investments"` no longer includes `MarketableSecuritiesCurrent` (now `"Marketable Securities (Current)"`), so filers presenting both get both.
- Identity engine: identities for one target apply first-match-wins within a pass (`"Total Equity"` could appear twice).
- New `:dp-components` rule: `"DP (Compustat)"` prefers Depreciation + Amortization of Intangibles over the combined cash-flow D&A tag, whose scope can exceed DP (AMZN FY2023: 48.7B tagged vs 30.9B); COGS and OIBDP consume it.

## [0.3.0] — 2026-07-28

### Added
- **Reclassification rule engine and `:view :compustat` (`edgar.reclass`)**: `(e/income "AAPL" :view :compustat)` adds line items approximating Compustat item definitions alongside the originals. Rules are EDN data (`resources/edgar/reclass/compustat-income.edn`) applied on top of the standardized view; reclassified rows carry `:method :reclassified`, `:rule`, and `:derived-from`. Inspect them with `(e/reclass-rules :income)`. Income statement only.
- Line items: `"COGS (Compustat)"` (cost of revenue less D&A from the cash flow), `"XSGA (Compustat)"` (SG&A + R&D, with an S&M + G&A fallback), `"OIADP (Compustat)"` (operating income plus restructuring, impairment and similar add-backs), `"OIBDP (Compustat)"`, `"XOPR (Compustat)"`, `"DP (Compustat)"`, `"Special Items (Compustat)"`, `"Gross Profit (Compustat)"`, `"Revenue (Compustat)"` (net of excise taxes).
- Engine semantics: formula ops `:=`/`:+`/`:-`/`:neg-sum` with `[:opt x]` operands; guards `[:lt a b]`, `[:gt a b]`, `[:concept-not-in item #{...}]`; rules apply in order, first rule per target wins, iterated to a fixpoint. 10-Q reclassified rows get `:val-q`/`:val-ltm`.
- New income statement chains feeding the rules (available in all views): `"Selling and Marketing Expense"`, `"General and Administrative Expense"`, `"Marketing Expense"`, `"Fulfillment Expense"`, `"Other Operating Expense"`, `"Excise Taxes"`, `"Restructuring Charges"`, `"Impairment Charges"`, `"Goodwill Impairment"`, `"Acquisition-Related Costs"`, `"Litigation Settlement"`.
- `examples/compustat_validation.clj`: `annual-compustat-items` and `validate-reclass`.

### Changed
- **License switched from EPL-2.0 to Apache-2.0**, from this version on; artifacts through 0.2.1 were published under EPL-2.0.
- Added CONTRIBUTING.md (no pull requests; bug reports via GitHub issues welcome).

## [0.2.1] — 2026-07-15

### Added
- **Compustat validation study — `examples/compustat_validation.clj`**: the standardized statements graded against licensed Compustat data for 19 large filers (13 industrials/tech, 3 banks, 3 insurers).
- `edgar.validation/compare-to-benchmark` options: `:date-tolerance-days` (Compustat month-end vs exact 52/53-week dates; exact matches win), `:value-key` (compare `:val-q` or any column), and duration-aware ranking (the longest window wins per date, so an annual benchmark never matches a Q4 row).
- Derived bank line item `"Total Gross Revenue"` = Interest Income + Noninterest Income (`:view :standardized`).
- Income chains: `"Shares Basic"`/`"Shares Diluted"` for banks and insurers; `"Interest Expense"`; `"Depreciation"` / `"Amortization of Intangibles"` with a derived `"D&A"`; more `"Cash and Equivalents"` fallbacks (`CashAndDueFromBanks`, the ASU 2016-18 restricted-cash tag).
- Balance sheet line items `"Accounts Payable"`, `"Current Debt"`, `"Income Taxes Payable"`, `"Preferred Stock"`, `"Noncontrolling Interest"`, `"Total Equity"`; cash flow line items `"Stock Issued"`, `"Deferred Taxes (CF)"`; more tag variants for `"LT Debt Issued"`/`"LT Debt Repaid"` and `"Short-Term Investments"`.
- Identities: `"Total Equity"` = Stockholders Equity + Noncontrolling Interest (the incl-NCI tag now labels as Total Equity), and derived-only `"Working Capital"`.

### Changed
- Cash-flow chains: `...ContinuingOperations` variants for operating/investing/financing cash flow; income tax gains the `...ContinuingOperations` fallback.
- Bank income chains: `"Total Revenue"` is the gross `Revenues` tag; `RevenuesNetOfInterestExpense` is a separate `"Total Net Revenue"` line item.

## [0.2.0] — 2026-07-15

Four features that passed the offline test suite were broken against the live SEC API (the fixtures encoded API formats that don't exist). All four are fixed, the fixtures now mirror the real formats, and the financial-statement layer gains standardization features.

### Fixed
- **`e/frame` returned garbage** against the real frames endpoint (map-shaped `:data`). Fixed; `:cik` is zero-padded and results are sorted by `:val` descending, as documented.
- **`get-quarterly-index` returned zero rows** (it split the fixed-width `company.idx` on `|`). It now reads `master.idx`; 2024 Q1 parses 370,304 filings.
- **10-Q `:val-q` was wrong and `:val-ltm` was always nil** (derivation keyed on the filing's `:fy`/`:fp`, and 10-Q data has no fiscal Q4). Rewritten on actual date windows: a new `:duration-months` column (3/6/9/12, tolerant of 52/53-week calendars), quarters from YTD differencing, 10-K rows giving Q4 = FY − 9M, and LTM from four consecutive quarters.
- `to-wide` prefers the longest-duration (YTD) row when a 3-month and a YTD row share `[end line-item]`.
- `add-market-cap-rank` threw on every call.
- Form 4: a filing without an XML attachment returns nil instead of crashing the XML parser.

### Added
- **Three statement views** (`:view` on `e/income`, `e/balance`, `e/cashflow`, `e/financials`): `:as-reported` (as filed, no dedup or mapping), `:normalized` (default; rows carry `:method :direct`), and `:standardized` (missing line items imputed from identities such as Gross Profit = Revenue − Cost of Revenue and Free Cash Flow = OCF − Capex; derived rows carry `:method :derived` and `:derived-from`).
- **Industry-aware routing** (`:industry`): banks (SIC 6000–6199, 6712) and insurers (6300–6399, 6411) get industry-specific income chains; `:industry :standard` forces the generic ones.
- **Concept chains as EDN** under `resources/edgar/concepts/`, exposed as public vars; `(e/concepts-for :income :industry :bank)`.
- **Unmapped-concept logging**: `e/unmapped-concepts`, `e/clear-unmapped-concepts!`, `e/save-unmapped-concepts!`.
- **`edgar.validation/compare-to-benchmark`**: match rate, mismatches with relative diffs, and missing items against a benchmark dataset.
- **`edgar.fsds`**: SEC Financial Statement Data Sets — `quarter-url`, `download-quarter!`, `load-table` (`:sub`/`:num`/`:pre`/`:tag`).
- **Bounded raw-response cache**: filing HTML, indexes and `.idx` files (64 entries, 1 h), so `e/text` → `e/items` → `e/tables` hits the network once.
- **EFTS pagination**: `e/search-filings` and `e/search` page with `from=` offsets, so `:limit` beyond one page works.

### Changed
- `get-filings` fetches extra submission chunks lazily and keeps the result date-descending past the first ~1,000 filings.
- Item extraction: `:title` no longer truncates mid-word, and the heading is no longer repeated at the start of `:text`.
- Capex chain gains `PaymentsToAcquireProductiveAssets` (AMZN).

## [0.1.9] — 2026-03-17

### Fixed
- `ticker->cik` no longer rebuilds the ticker map on every call (#2).
- `e/tables`: blank header cells no longer collapse columns and misalign data rows (#6).
- `:shape :wide` dropped `:val-q`/`:val-ltm`; 10-Q wide output now has `"<line-item> (Q)"` / `"<line-item> (LTM)"` columns (#8).
- `e/filing` no longer fetches every page to return the nth filing (#1).
- Filing index `:name` came from the wrong cell when the description had a link (#5).
- `get-quarterly-index`: fragile header skip and wrong column mapping (#3).
- Plain-text item extraction included the heading line in `:text` (#12).
- `get-concept-frame` crashed on a missing `:columns` key (#13).
- `e/cik`, `e/company`, `e/company-name`, `e/company-metadata` now validate their arguments (#15).
- Cache eviction no longer scans the whole cache on every write (#10).
- `filing-save-all!` deduplicates repeated file names in the filing index (#9).

### Added
- `e/filing-document` — fetch a named document from a filing as a string (#16).

## [0.1.8] — 2026-03-17

### Added
- Quarterly and LTM derivation for 10-Q income and cash-flow queries: `:val-q` (single quarter from YTD subtraction) and `:val-ltm` (sum of four consecutive quarters); nil when a prior period is missing.

## [0.1.7] — 2026-03-17

### Fixed
- Overlapping chain candidates produced duplicate rows per period (e.g. two cash concepts for `"Cash and Equivalents"`); the highest-priority concept now wins per `[line-item unit start end]`.

### Changed
- `"Long-Term Debt"` prefers `LongTermDebtNoncurrent` over `LongTermDebt`.
- `"Operating Expenses"` (`OperatingExpenses`) and `"Total Costs and Expenses"` (`CostsAndExpenses`) are separate line items.
- `"Net Change in Cash"` prefers the ASU 2016-18 tag (including restricted cash and FX effects).

## [0.1.6] — 2026-03-16

### Fixed
- Restatement dedup (and the `:as-of` panel path) collapsed distinct 10-Q duration windows ending on the same date; the key is now `[concept unit start end]`.
- A company that switched tags (e.g. `SalesRevenueNet` → `Revenues`) lost its historical periods; every present chain candidate now maps to its label.
- Item extraction returned `{}` for amended forms (`10-K/A`, `10-Q/A`, `8-K/A`).
- `company-cik` throws `::edgar.company/unknown-ticker` for unknown tickers instead of returning nil.
- `search-companies` returned raw search payloads; it returns `{:entity-name :cik :location :inc-states}`.
- `download-filings!` returns `{:status :skipped :reason :no-primary-doc}` when a filing has no primary document.
- The TTL cache now evicts expired entries.

## [0.1.5] — 2026-03-16

### Fixed
- HTTP retry on 429/5xx and transport errors never fired; exhausted retries throw `::http-error`.
- Plain-text filings never reached the plain-text item extractor.
- Item text bled across unrequested items when using `:items`.
- 13F-HR: manager and summary were nil for two-document submissions.
- `e/save!` / `e/save-all!` corrupted binary attachments (PDF, images, spreadsheets).
- `download-filings!` with `:download-all?` returns one `{:status :ok :paths [...]}` envelope per filing.
- nil address and period fields came back as the string `"nil"`.
- `e/tables`: one blank cell made a numeric column a string column; `<th>`/`<td>` order was lost; `colspan` was ignored; nil or plain-text HTML crashed.
- `xbrl/get-facts-dataset` `:sort :asc` was a no-op and `:desc` relied on SEC delivery order.
- Docstrings of `e/items`, `e/item`, `e/exhibits` described the wrong return shapes.

## [0.1.4] — 2026-03-16

### Fixed
- Every ticker → CIK lookup threw `MissingFormatArgumentException`; CIK → ticker lost precision on large CIKs.
- `e/text` duplicated text and leaked `<script>`/`<style>` content.
- Form 4: the inline-XBRL instance could be parsed instead of the ownership XML.
- Statement `:line-item` sorted Z→A within each period.
- `e/pivot`, `e/panel :as-of` and `:shape :wide` dropped rows with nil-valued columns (wide balance sheets came out empty).
- Filers with more than 1,000 filings (e.g. AAPL) were truncated to the first 1,000.
- `latest-effective-filing` never found amendments.
- 13F-HR: holdings were empty for modern submissions (separate `INFORMATION TABLE` attachment, `ns1:`-prefixed XML).
- Statements dropped most rows: instant/duration filtering keyed on the sparsely populated `:frame`.
- Statement functions crashed on an empty facts dataset.

## [0.1.3] — 2026-03-15

### Fixed
- Form 4 / Form 144 filings 404'd on a phantom `.html` index entry.
- Non-breaking spaces broke item-heading detection and number parsing in tables.
- `e/text` included CSS and JavaScript.
- `e/save!` threw when a filing had no primary document (now returns nil).
- `filing-by-accession` always returned `:filingDate nil`.

### Added
- `:url` on every filing map (the primary document's archive URL).
- `e/doc-url` — the archive URL of any named document in a filing.

## [0.1.2] — 2026-03-15

*(entry reconstructed 2026-08-01 from the v0.1.1..v0.1.2 git history — the release predates the consolidated changelog)*

### Added
- `:url` field on filing maps in `enrich-filing`.

### Fixed
- 404 on Form 4/144 filings: phantom `.html` entries filtered from the filing index.
- Non-breaking-space handling in `tables` node-text and item extraction; primary-doc deduplication.
- `filing-text` no longer leaks CSS/JS; `filing-save!` handles a nil primary document.
- `filing-by-accession` returned `:filingDate` always nil.

## [0.1.1] — 2026-03-14

### Fixed
- Archive URLs used the zero-padded CIK, which the SEC archives reject.
- The filing index is parsed from the HTML index page (the SEC no longer serves the JSON index for recent filings).

## [0.1.0] — 2026-03-14

Initial release.

- `edgar.api` facade (`[edgar.api :as e]`) with Malli-validated arguments (`edgar.schema`); ticker or CIK accepted everywhere; keyword options.
- Company lookup: `e/cik`, `e/company`, `e/company-name`, `e/company-metadata` (SIC, fiscal year end, state of incorporation, addresses, former names), `e/search`.
- Filings: `e/filings` and `e/filing` with full pagination for large filers and amendments excluded by default (`:include-amends? true`), `e/latest-effective-filing`, `e/filing-by-accession`, `e/daily-filings`, `e/search-filings`, `e/filings-dataset`.
- Filing content: `e/html`, `e/text`; item-section extraction (`e/items`, `e/item`) returning full section bodies as `{:title :text :method}` for HTML and plain-text 10-K and 10-Q filings, plus `extract/batch-extract!`; HTML tables as datasets (`e/tables`); exhibits and XBRL documents (`e/exhibits`, `e/exhibit`, `e/xbrl-docs`); `e/save!` and `e/save-all!`.
- Form parsers through the `filing-obj` multimethod (`e/obj`): Form 4 and 13F-HR (XML era), loaded together by `edgar.forms`.
- XBRL: `e/facts` (with `:label` and `:description`), `e/concepts`, `e/frame`.
- Financial statements: `e/income`, `e/balance`, `e/cashflow`, `e/financials` with concept fallback chains, restatement dedup, duration/instant filtering, `:shape :wide`, and point-in-time `:as-of`.
- Panels: `e/panel` (with `:as-of`) and `e/pivot`.
- Bulk downloads (`edgar.download`): `download-filings!`, `download-batch!` (bounded `:parallelism`, `:skip-existing?`), `download-index!`, returning `{:status :ok|:skipped|:error ...}` envelopes.
- HTTP layer: SEC User-Agent identity (`e/init!`), 10 requests/second rate limiter, in-memory TTL cache, retry with exponential backoff on 429/5xx.
- Four unused dependencies (`next.jdbc`, `honeysql`, `sqlite-jdbc`, `datajure`) moved to an optional `:future` alias.

[Unreleased]: https://github.com/clojure-finance/edgarjure/compare/v0.5.17...HEAD
[0.5.17]: https://github.com/clojure-finance/edgarjure/compare/v0.5.16...v0.5.17
[0.5.16]: https://github.com/clojure-finance/edgarjure/compare/v0.5.15...v0.5.16
[0.5.15]: https://github.com/clojure-finance/edgarjure/compare/v0.5.14...v0.5.15
[0.5.14]: https://github.com/clojure-finance/edgarjure/compare/v0.5.13...v0.5.14
[0.5.13]: https://github.com/clojure-finance/edgarjure/compare/v0.5.12...v0.5.13
[0.5.12]: https://github.com/clojure-finance/edgarjure/compare/v0.5.11...v0.5.12
[0.5.11]: https://github.com/clojure-finance/edgarjure/compare/v0.5.10...v0.5.11
[0.5.10]: https://github.com/clojure-finance/edgarjure/compare/v0.5.9...v0.5.10
[0.5.9]: https://github.com/clojure-finance/edgarjure/compare/v0.5.8...v0.5.9
[0.5.8]: https://github.com/clojure-finance/edgarjure/compare/v0.5.7...v0.5.8
[0.5.7]: https://github.com/clojure-finance/edgarjure/compare/v0.5.6...v0.5.7
[0.5.6]: https://github.com/clojure-finance/edgarjure/compare/v0.5.5...v0.5.6
[0.5.5]: https://github.com/clojure-finance/edgarjure/compare/v0.5.4...v0.5.5
[0.5.4]: https://github.com/clojure-finance/edgarjure/compare/v0.5.3...v0.5.4
[0.5.3]: https://github.com/clojure-finance/edgarjure/compare/v0.5.2...v0.5.3
[0.5.2]: https://github.com/clojure-finance/edgarjure/compare/v0.5.1...v0.5.2
[0.5.1]: https://github.com/clojure-finance/edgarjure/compare/v0.5.0...v0.5.1
[0.5.0]: https://github.com/clojure-finance/edgarjure/compare/v0.4.2...v0.5.0
[0.4.2]: https://github.com/clojure-finance/edgarjure/compare/v0.4.1...v0.4.2
[0.4.1]: https://github.com/clojure-finance/edgarjure/compare/v0.4.0...v0.4.1
[0.4.0]: https://github.com/clojure-finance/edgarjure/compare/v0.3.0...v0.4.0
[0.3.0]: https://github.com/clojure-finance/edgarjure/compare/v0.2.1...v0.3.0
[0.2.1]: https://github.com/clojure-finance/edgarjure/compare/v0.2.0...v0.2.1
[0.2.0]: https://github.com/clojure-finance/edgarjure/compare/v0.1.9...v0.2.0
[0.1.9]: https://github.com/clojure-finance/edgarjure/compare/v0.1.8...v0.1.9
[0.1.8]: https://github.com/clojure-finance/edgarjure/compare/v0.1.7...v0.1.8
[0.1.7]: https://github.com/clojure-finance/edgarjure/compare/v0.1.6...v0.1.7
[0.1.6]: https://github.com/clojure-finance/edgarjure/compare/v0.1.5...v0.1.6
[0.1.5]: https://github.com/clojure-finance/edgarjure/compare/v0.1.4...v0.1.5
[0.1.4]: https://github.com/clojure-finance/edgarjure/compare/v0.1.3...v0.1.4
[0.1.3]: https://github.com/clojure-finance/edgarjure/compare/v0.1.2...v0.1.3
[0.1.2]: https://github.com/clojure-finance/edgarjure/compare/v0.1.1...v0.1.2
[0.1.1]: https://github.com/clojure-finance/edgarjure/compare/v0.1.0...v0.1.1
[0.1.0]: https://github.com/clojure-finance/edgarjure/releases/tag/v0.1.0
