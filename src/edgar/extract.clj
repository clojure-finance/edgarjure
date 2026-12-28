(ns edgar.extract
  (:require [edgar.filing :as filing]
            [edgar.pages :as pages]
            [edgar.references :as references]
            [edgar.schema :as schema]
            [edgar.text :as text]
            [clojure.string :as str]
            [babashka.fs :as fs]))

;;; ---------------------------------------------------------------------------
;;; Item definitions per form type
;;; Maps item-id -> human-readable label
;;; ---------------------------------------------------------------------------

(def items-10k
  {"1" "Business"
   "1A" "Risk Factors"
   "1B" "Unresolved Staff Comments"
   "1C" "Cybersecurity"
   "2" "Properties"
   "3" "Legal Proceedings"
   "4" "Mine Safety Disclosures"
   "5" "Market for Registrant Common Equity"
   "6" "Selected Financial Data"
   "7" "Management's Discussion and Analysis"
   "7A" "Quantitative and Qualitative Disclosures About Market Risk"
   "8" "Financial Statements and Supplementary Data"
   "9" "Changes in and Disagreements with Accountants"
   "9A" "Controls and Procedures"
   "9B" "Other Information"
   "9C" "Disclosure Regarding Foreign Jurisdictions that Prevent Inspections"
   "10" "Directors, Executive Officers and Corporate Governance"
   "11" "Executive Compensation"
   "12" "Security Ownership of Certain Beneficial Owners"
   "13" "Certain Relationships and Related Transactions"
   "14" "Principal Accountant Fees and Services"
   "15" "Exhibits and Financial Statement Schedules"
   "16" "Form 10-K Summary"})

(def items-10q
  {"I-1" "Financial Statements"
   "I-2" "Management's Discussion and Analysis"
   "I-3" "Quantitative and Qualitative Disclosures About Market Risk"
   "I-4" "Controls and Procedures"
   "II-1" "Legal Proceedings"
   "II-1A" "Risk Factors"
   "II-2" "Unregistered Sales of Equity Securities"
   "II-3" "Defaults Upon Senior Securities"
   "II-4" "Mine Safety Disclosures"
   "II-5" "Other Information"
   "II-6" "Exhibits"})

(def items-8k
  {"1.01" "Entry into a Material Definitive Agreement"
   "1.02" "Termination of a Material Definitive Agreement"
   "1.03" "Bankruptcy or Receivership"
   "1.04" "Mine Safety - Reporting of Shutdowns and Patterns of Violations"
   "1.05" "Material Cybersecurity Incidents"
   "2.01" "Completion of Acquisition or Disposition of Assets"
   "2.02" "Results of Operations and Financial Condition"
   "2.03" "Creation of a Direct Financial Obligation or an Obligation under an Off-Balance Sheet Arrangement"
   "2.04" "Triggering Events That Accelerate or Increase a Direct Financial Obligation or an Obligation under an Off-Balance Sheet Arrangement"
   "2.05" "Costs Associated with Exit or Disposal Activities"
   "2.06" "Material Impairments"
   "3.01" "Notice of Delisting or Failure to Satisfy a Continued Listing Rule or Standard; Transfer of Listing"
   "3.02" "Unregistered Sales of Equity Securities"
   "3.03" "Material Modification to Rights of Security Holders"
   "4.01" "Changes in Registrant's Certifying Accountant"
   "4.02" "Non-Reliance on Previously Issued Financial Statements or a Related Audit Report or Completed Interim Review"
   "5.01" "Changes in Control of Registrant"
   "5.02" "Departure of Directors or Certain Officers; Election of Directors; Appointment of Certain Officers; Compensatory Arrangements of Certain Officers"
   "5.03" "Amendments to Articles of Incorporation or Bylaws; Change in Fiscal Year"
   "5.04" "Temporary Suspension of Trading Under Registrant's Employee Benefit Plans"
   "5.05" "Amendments to the Registrant's Code of Ethics, or Waiver of a Provision of the Code of Ethics"
   "5.06" "Change in Shell Company Status"
   "5.07" "Submission of Matters to a Vote of Security Holders"
   "5.08" "Shareholder Director Nominations"
   "6.01" "ABS Informational and Computational Material"
   "6.02" "Change of Servicer or Trustee"
   "6.03" "Change in Credit Enhancement or Other External Support"
   "6.04" "Failure to Make a Required Distribution"
   "6.05" "Securities Act Updating Disclosure"
   "6.06" "Static Pool"
   "6.10" "Alternative Filings of Asset-Backed Issuers"
   "7.01" "Regulation FD Disclosure"
   "8.01" "Other Events"
   "9.01" "Financial Statements and Exhibits"})

(def items-10ksb
  "Form 10-KSB (Regulation S-B small business issuers, until 2009). Its
   numbering differs from the 10-K: MD&A is item 6, financial statements
   item 7, controls and procedures 8A."
  {"1" "Description of Business"
   "2" "Description of Property"
   "3" "Legal Proceedings"
   "4" "Submission of Matters to a Vote of Security Holders"
   "5" "Market for Common Equity and Related Stockholder Matters"
   "6" "Management's Discussion and Analysis or Plan of Operation"
   "7" "Financial Statements"
   "8" "Changes in and Disagreements with Accountants"
   "8A" "Controls and Procedures"
   "8B" "Other Information"
   "9" "Directors, Executive Officers, Promoters and Control Persons"
   "10" "Executive Compensation"
   "11" "Security Ownership of Certain Beneficial Owners and Management"
   "12" "Certain Relationships and Related Transactions"
   "13" "Exhibits"
   "14" "Principal Accountant Fees and Services"})

(def ^:private earlier-labels
  "Labels that items had in earlier years, to recognize their titles."
  {"4" "Submission of Matters to a Vote of Security Holders"
   "6" "Reserved"
   "14" "Exhibits, Financial Statement Schedules and Reports on Form 8-K"
   "II-2" "Changes in Securities and Use of Proceeds"
   "II-4" "Submission of Matters to a Vote of Security Holders"})

(def ^:private form-families
  "Form type (without /A) -> the form whose item list it uses. 10-K405 (a
   10-K with the Item 405 box checked, until 2002) and the 10-KT / 10-QT
   transition reports share the 10-K / 10-Q items; 10-QSB follows the 10-Q
   part/item layout."
  {"10-K" "10-K" "10-K405" "10-K" "10-KT" "10-K" "10-KT405" "10-K"
   "10-KSB" "10-KSB" "10-KSB40" "10-KSB"
   "10-Q" "10-Q" "10-QT" "10-Q" "10-QSB" "10-Q"
   "8-K" "8-K"})

(defn- form-family
  "The base form (\"10-K\", \"10-KSB\", \"10-Q\", \"8-K\") whose items a form
   type uses, or nil for forms without an item list. Amendments (/A)
   follow their base form."
  [form]
  (form-families (str/replace (str/upper-case (or form "")) #"/A$" "")))

(defn items-for-form
  "Item id -> label map for a form type: 10-K (and 10-K405, 10-KT,
   10-KT405), 10-KSB (and 10-KSB40), 10-Q (and 10-QT, 10-QSB), 8-K, each
   with its /A amendment. {} for other forms."
  [form]
  (case (form-family form)
    "10-K" items-10k
    "10-KSB" items-10ksb
    "10-Q" items-10q
    "8-K" items-8k
    {}))

;;; ---------------------------------------------------------------------------
;;; Item pattern
;;; ---------------------------------------------------------------------------

(defn- item-id-regex
  "Source of the regex of an item id: \"1\", \"9A\", \"5.07\", \"II-1A\", and the
   spellings \"1(A)\", \"1.A.\" and \"1.A Risk\" of a lettered item. A plain letter suffix
   is only taken when it is not followed by a lower-case letter. A longer
   number is no item (\"Item 1119 of Regulation AB\"). part-regex matches the
   part and what separates it from the number (\"II-\")."
  [part-regex]
  (str "(?:" part-regex ")?\\d{1,2}(?!\\d)"
       "(?:[A-Z](?!(?-i:[a-z]))|(?<=[1789])(?:\\((?-i:[A-C])\\)|\\.(?-i:[A-C])(?=\\.|[ \\t]+(?-i:[A-Z]))))?"
       "(?:\\.\\d{2})?"))

(defn- letter-one-regex
  "Source of the regex of an item number 1 typed as a letter, \"Item I.
   Business\", \"Item l. Business\" or \"ITEM I. - BUSINESS\", with space as the
   character class of white space: only before the title of an Item 1, and \"and 2\" at most
   between them."
  [space]
  (str "(?-i:[Il])(?=(?:" space "+(?:and|&)" space "+2)?(?:" space "*[.:\\-–—]){0,3}" space "*"
       "(?:description" space "+of" space "+)?(?:(?:the|our)" space "+)?"
       "(?:business|financial" space "+statements|legal" space "+proceedings))"))

(def ^:private item-word
  "Source of the regex of the word before an item number, with what stands
   between the two: \"Item \", \"Item\" right before the number, \"Item. \" and
   \"Item No. \". %s is the character class of white space."
  "item(?:\\.?%1$s+(?:no\\.?%1$s*)?|(?=\\d)")

(defn- more-ids-regex
  "Source of the regex of the further ids of a combined heading, the
   \" and 2\" of \"Items 1 and 2. Business and Properties\", with space as the
   character class of white space. What follows must not look like prose
   (\"Items 7 and 8 of this report\") or a list of paragraphs (\"Items 8,
   14(a) and (c)\")."
  [space]
  (str "(?:" space "*[.,]?" space "*(?:(?:and|&|,)" space "*)+(?:items?" space "+)?"
       "\\d{1,2}(?!\\d)(?:[A-C](?!(?-i:[a-z])))?(?:\\.\\d{2})?)++"
       "(?!" space "*+[.:\\-–—]?+" space "*+(?:(?-i:[a-z])|\\())"))

(def item-pattern
  "Matches an item heading at the start of a text. Group 1 is the item id
   (\"1\", \"1C\", \"9A\", \"5.07\", \"II-1A\"; also as written in \"1(A)\" and
   \"1.A.\"), group 2 the title. A letter suffix is only taken when it is not
   followed by a lower-case letter, so \"Item 1Business\" (adjacent spans)
   reads as item 1, not 1B. An all-caps title glued to the number
   (\"ITEM 1BUSINESS\") still yields a letter here; resolve-letter-suffix
   sorts that out. The space before the number may be missing (\"Item7.\"),
   and \"Item. 1\" and \"Item No. 1\" are read too. An Item 1 may have a letter
   for its number (\"Item I. Business\", see letter-one-regex). A combined
   heading (\"Items 1 and 2. Business and Properties\") has the id of its first
   item."
  (let [id (item-id-regex "[IVX]+\\s*[-\\s]\\s*")
        ;; or an \"and\" at the end, when the rest is in the next table cell
        more (str "(?:" (more-ids-regex "\\s") "|\\s*[.,]?\\s*(?:and|&)\\s*$)")]
    (re-pattern (str "(?i)^\\s*" (format item-word "\\s") "|s\\s+(?=" id more "))"
                     "(" id "|" (letter-one-regex "\\s") ")(?:" more ")?"
                     "\\s*[.:\\-–—]?\\s*(.{0,160})"))))

(def ^:private lettered-items
  "Item numbers that exist with a letter suffix (10-K, 10-KSB; the 10-Q's
   Part II item 1A), without any part prefix."
  #{"1A" "1B" "1C" "7A" "8A" "8B" "9A" "9B" "9C"})

(defn- resolve-letter-suffix
  "Decide whether a capital letter right after an item number belongs to
   the id or to a title glued to it (all-caps, no space: \"ITEM 1BUSINESS\",
   \"ITEM 2PROPERTIES\"). id and title are as captured; glued? is true when
   the title starts immediately after the id. The letter moves back to the
   title when the id is not a lettered item (1A 1B 1C 7A 8A 8B 9A 9B 9C), or
   when letter + title begins with the first word of the bare item's title
   (item 1 \"Business\", item 9 \"Changes ...\"; looked up in items-map,
   falling back to the 10-K items). Returns [id title]."
  [id title glued? items-map]
  (let [[_ base letter] (re-matches #"(?i)(.*\d)([A-Z])" id)]
    (if-not (and glued? letter)
      [id title]
      (let [number (str/upper-case (str/replace base #"^.*-" ""))
            glued (str letter title)
            base-title (or (get items-map number) (get items-10k number))
            first-word (some->> base-title (re-find #"^[A-Za-z']+") str/upper-case)]
        (if (or (not (lettered-items (str number (str/upper-case letter))))
                (and first-word (str/starts-with? (str/upper-case glued) first-word)))
          [base glued]
          [id title])))))

(def ^:private part-pattern
  "Matches a PART I / PART II heading at the start of a short text."
  #"(?i)^\s*part\s+(I{1,3}|IV)\b")

(defn- clean-title
  "Trim a captured heading title, dashes around it included; when the regex
   capture hit its length cap, drop the trailing partial word so titles never
   end mid-word."
  [s]
  (let [t (str/trim (str s))
        t (if (>= (count t) 160) (str/replace t #"\s+\S*$" "") t)]
    (str/replace t #"^[\s\-–—|]+|\s+[\-–—|]*$" "")))

;;; ---------------------------------------------------------------------------
;;; Hickory tree utilities
;;; ---------------------------------------------------------------------------

(defn- leading-text
  "The start of edgar.text/node-text: at least the first n non-blank
   characters, or all of it when there are fewer. Every kind of space is an
   ordinary one: some filing software writes \"Item&#8201;5.02\" with a thin
   space. Elements nest, so building the whole text of each one would take time
   that grows with size times depth."
  [node n]
  (let [sb (StringBuilder.)]
    (letfn [(append [^long seen ^String s]
              (loop [i 0, seen seen]
                (if (and (< i (.length s)) (< seen (long n)))
                  (let [c (.charAt s i)
                        c (char (if (Character/isSpaceChar c) \space c))]
                    (.append sb c)
                    (recur (inc i) (if (Character/isWhitespace c) seen (inc seen))))
                  seen)))
            (walk [seen node]
              (cond
                (>= (long seen) (long n)) (reduced seen)
                (string? node) (append seen node)
                (= :comment (:type node)) seen
                (map? node) (reduce walk seen (:content node))
                :else seen))]
      (walk 0 node))
    (str sb)))

(defn- flatten-nodes
  "Return a flat indexed vector of all hickory nodes in document order. The
   text of a comment is blank, which keeps the positions."
  [tree]
  (let [result (transient [])]
    (letfn [(walk [node]
              (conj! result node)
              (when (map? node)
                (if (= :comment (:type node))
                  (run! (fn [_] (conj! result "")) (:content node))
                  (run! walk (:content node)))))]
      (walk tree))
    (persistent! result)))

;;; ---------------------------------------------------------------------------
;;; HTML heading boundary detection
;;;
;;; Strategy:
;;; 1. Flatten the full hickory tree into a document-order node sequence
;;; 2. Walk each node; when its text matches item-pattern, record the
;;;    node index as a boundary, unless it is a mention within a sentence
;;;    (within-sentence?) or has only a part of the number (cut-off-id?)
;;; 3. Leave out headings that begin no section: page headers that repeat
;;;    one, and "Item 1. Financial Statements" inside a 10-K (tidy-headings)
;;; 4. Deduplicate: keep only the *last* match per item-id (avoids
;;;    table-of-contents entries which come before the real heading), and
;;;    prefer matches outside tables that list several items
;;; 5. Slice the text pieces of the nodes (edgar.text/pieces, same positions)
;;;    between consecutive boundary indices, begin each slice after the whole
;;;    title (finish-heading) and join it
;;;
;;; Many filings set a heading as a small layout table, "Item 1." in one
;;; cell and "Business" in the next. Headings are therefore always looked for
;;; in the whole document; :remove-tables? only drops text afterwards.
;;; ---------------------------------------------------------------------------

(def ^:private heading-tags #{:h1 :h2 :h3 :h4 :h5 :h6 :p :div :span :td :th})

(def ^:private inline-tags
  "Tags of emphasis and links. A heading may be all there is in one, right in
   a large element: \"...<br><b>Item 1. Business</b><br>...\"."
  #{:b :strong :font :a :u :i :em})

(def ^:private part-prefix
  "A PART heading right before an item heading, in the same element: \"PART I,
   Item 1. Business\". Group 1 is the part."
  #"(?i)^\s*part\s+(I{1,3}|IV)\b[\s.,:;\-–—]*(?=item(?:s?\s|\.|\d))")

(defn- item-start
  "[text part] of a text that may begin with an item heading: the text without
   a PART heading before the item (part, else nil), and with an \"I TEM\" that
   an anchor or a line break splits in one word."
  [s]
  (let [[prefix part] (re-find part-prefix s)
        s (cond-> s prefix (subs (count prefix)))]
    [(str/replace s #"(?i)^(\s*)i\s+tem(?=s?\s|\.|\d)" "$1Item")
     (some-> part str/upper-case)]))

(defn- subtree-node-count
  "Number of nodes (elements and strings) a node contributes to the
   flattened document-order sequence — itself plus all descendants."
  [node]
  (if (map? node)
    (reduce + 1 (map subtree-node-count (:content node)))
    1))

(defn- normalize-item-id
  "Canonical form of an item id, used both for ids captured from headings
   and for user-supplied ids: trimmed, separators before a digit collapsed
   to a dash, a letter without its parentheses or period, upper-cased
   (\"i 1\" -> \"I-1\", \"1a\" -> \"1A\", \"1(A)\" and \"1.A\" -> \"1A\"). A lone
   \"I\" or \"l\" is a 1 typed as a letter."
  [s]
  (-> s
      str/trim
      (str/replace #"^[Il]$" "1")
      (str/replace #"\s*[-\s]\s*(?=\d)" "-")
      (str/replace #"(?<=\d)[.(]([A-Za-z])\)?$" "$1")
      str/upper-case))

(defn- heading-id+title
  "[id title] of the item heading matched by m (a Matcher of item-pattern
   or text-item-pattern right after a successful find), with
   resolve-letter-suffix applied."
  [^java.util.regex.Matcher m items-map]
  (resolve-letter-suffix (.group m 1) (.group m 2)
                         (= (.end m 1) (.start m 2))
                         items-map))

(defn- with-part
  "Prefix an item id with its PART (\"1A\" in Part II -> \"II-1A\"), as used by
   the 10-Q item ids. Ids that already carry a part, or that appear before any
   PART heading, are returned unchanged."
  [item-id part]
  (if (and part (not (str/includes? item-id "-")))
    (str part "-" item-id)
    item-id))

(defn- table-spans
  "The <table> elements of the flat node sequence in document order, as
   {:start :end} index ranges (:end exclusive). Tables nest."
  [flat-nodes]
  (into []
        (keep-indexed (fn [i node]
                        (when (and (map? node) (= :table (:tag node)))
                          {:start i :end (+ i (subtree-node-count node))})))
        flat-nodes))

(defn- heading-cells
  "The texts of the non-blank cells of a table that is nothing but an item
   heading: \"Item 1. Business\" in one cell, or the number in one and the
   title in another. nil for any other table."
  [table-node]
  (let [cells (->> (flatten-nodes table-node)
                   (filter #(#{:td :th} (:tag %)))
                   (map #(str/trim (str/replace (leading-text % 500) #"\s+" " ")))
                   (remove str/blank?))]
    (when (and (<= 1 (bounded-count 3 cells) 2)
               (re-find item-pattern (first (item-start (str/join " " cells))))
               (every? #(< (count %) 200) cells))
      cells)))

(defn- split-row?
  "True for a table row with the word \"Item\" in a cell of its own, before
   the number in the next one."
  [row]
  (let [cells (->> (:content row)
                   (filter #(#{:td :th} (:tag %)))
                   (map #(str/trim (leading-text % 20)))
                   (remove str/blank?))]
    (boolean (and (second cells)
                  (re-matches #"(?i)items?" (first cells))
                  (re-find #"^\d" (second cells))))))

(defn- mark-tables
  "Adds to each candidate heading :table, the index of the innermost table
   around its text (nil outside tables; a <div> may have the table of contents
   in it), and :rank, how much it looks like the heading of a section:
     2 - outside tables, or a table that is nothing but this heading
     1 - in another table: one that lays out the filing itself, or an
         exhibit list
     0 - in a list of items, such as a table of contents or a
         cross-reference index: at least three different items and little
         text for each, or for each of its entries when an item has several
         (white space does not count).
   A heading of rank 0 also has :entry-end, where its entry ends: at the next
   heading of another item in the table, or with the table."
  [candidates flat-nodes]
  (let [spans (table-spans flat-nodes)
        blank-text? #(or (not (string? %)) (str/blank? (text/node-text %)))
        innermost (fn [{:keys [node-index]}]
                    (let [i (first (drop-while #(blank-text? (nth flat-nodes %))
                                               (range node-index (count flat-nodes))))]
                      (:start (last (filter (fn [{:keys [start end]}] (< start (or i node-index) end))
                                            spans)))))
        marked (mapv #(assoc % :table (innermost %)) candidates)
        rank (fn [table in-table]
               (let [node (nth flat-nodes table)
                     n (count (distinct (map :item-id in-table)))
                     entries (count (partition-by :item-id in-table))
                     size (count (str/replace (str/trim (text/node-text node)) #"\s+" " "))]
                 (cond
                   (and (>= n 3) (< size (* (max n entries) 400))) 0
                   (heading-cells node) 2
                   :else 1)))
        by-table (dissoc (group-by :table marked) nil)
        ranks (into {nil 2}
                    (map (fn [[table in-table]] [table (rank table in-table)]))
                    by-table)
        entry-end (fn [{:keys [table item-id node-index]}]
                    (or (some #(when (and (< node-index (:node-index %)) (not= item-id (:item-id %)))
                                 (:node-index %))
                              (by-table table))
                        (+ table (subtree-node-count (nth flat-nodes table)))))]
    (mapv (fn [h]
            (let [rank (ranks (:table h))]
              (cond-> (assoc h :rank rank)
                (zero? rank) (assoc :entry-end (entry-end h)))))
          marked)))

(defn- table-heading
  "Completes a heading that is a table of its own with the title in a second
   cell: the title is read from both cells together and the body starts after
   the table. Other candidates are returned unchanged, also when the second
   cell goes on with the first sentences of the section."
  [{:keys [title table rank] :as candidate} flat-nodes]
  (let [node (when (and table (= 2 rank) (str/blank? title)) (nth flat-nodes table))
        cells (some-> node heading-cells)]
    (if (and (= 2 (count cells))
             (not (and (< 120 (count (second cells)))
                       (re-find #"\p{Ll}{2}[.;:]\s+\p{Lu}" (second cells)))))
      (assoc candidate
             :title (clean-title (nth (re-find item-pattern (first (item-start (str/join " " cells)))) 2))
             :body-start (+ table (subtree-node-count node)))
      candidate)))

;;; Which headings begin a section (HTML and plain text)

(defn- continued?
  "True for the title of a heading repeated on a later page: \"Business
   (Continued)\", \"Risk Factors - cont'd\"."
  [title]
  (boolean (re-find #"(?i)[(\[]\s*cont(?:inued|['’.]?d)?\.?\s*[)\]]|\bcont(?:inued|['’]d)\s*[.:]?\s*$"
                    (str title))))

(defn- label-words
  "The words of an item label or title that tell items apart."
  [s]
  (->> (re-seq #"[a-z]+" (str/lower-case (str s)))
       (remove #{"and" "of" "in" "or" "the" "with" "about" "for" "to" "s" "description"})))

(defn- named-items
  "The ids of the items whose label starts with two words that the title has
   next to each other (or with its only word): \"Consolidated Financial
   Statements\" names item 8 of a 10-K."
  [title items-map]
  (let [words (vec (label-words title))
        pairs (into (set (map vector words)) (map vec (partition 2 1 words)))]
    (set (keep (fn [[id label]] (when (pairs (vec (take 2 (label-words label)))) id))
               items-map))))

(def ^:private report-items
  "How the titles of the items of Form 8-K began until 2004, by number. A 10-K
   lists the reports filed in the last quarter with their items."
  {"1" #"(?i)^\W*changes? in control"
   "2" #"(?i)^\W*acquisitions? or dispositions? of assets"
   "3" #"(?i)^\W*bankruptcy or receivership"
   "4" #"(?i)^\W*changes? in (?:the )?registrant['’]?s['’]? certifying"
   "5" #"(?i)^\W*other events"
   "6" #"(?i)^\W*resignations? of (?:the )?registrant"
   "7" #"(?i)^\W*financial statements?\s?(?:,|and) .*exhibits"
   "8" #"(?i)^\W*changes? in fiscal year"
   "9" #"(?i)^\W*(?:regulation fd|sales of equity securities pursuant)"
   "12" #"(?i)^\W*(?:disclosure of )?results of operations and financial condition"})

(declare titled-item)

(defn- tidy-headings
  "Leaves out the item headings that do not begin a section. headings are
   maps with :item-id, :title and, from HTML, :rank (see mark-tables), in
   document order.
   - A heading marked as continued (in its title, or :continued?), when the
     item has one that is not.
   - The second and later of several headings of one item with no other item
     between them: page headers. Of different ranks, the highest counts.
     together? tells whether two of them are one heading found twice (nested
     elements); the last of those stands.
   - A heading whose title is that of another item, when the item also has a
     heading with its own title or none: \"Item 1. Financial Statements\",
     taken over from a 10-Q, in the financial statements of a 10-K. Or, for a
     number with a letter, when the title begins as that of the other item,
     which has a heading with it under its own number, and has no word of the
     label of the number: \"Item 1A. Directors and Executive Officers of the
     Registrant\" in a filing of 2003, before Item 1A were the risk factors,
     whose Item 10 has the same title. Within
     the item it names it is dropped; elsewhere it stays, without an
     :item-id, as the end of the section before it.
   - In a 10-K or 10-KSB, a heading with the title of an item of Form 8-K
     (report-items), from a list of the reports filed: \"Item 5. Other
     Events\", \"Item 7. Financial Statements and Exhibits\". It stays when
     the item has no other heading."
  [headings items-map together?]
  (let [named (memoize #(named-items % items-map))
        own-word (memoize (fn [id] (some->> (items-map id) label-words first (re-find #"^.{1,6}"))))
        own? (fn [{:keys [item-id title]}]
               (when-let [w (own-word item-id)]
                 (str/includes? (str/lower-case (str title)) w)))
        foreign? (fn [{:keys [item-id title] :as h}]
                   (and (items-map item-id) (not (own? h)) (seq (named title))))
        report-item? (fn [{:keys [item-id title]}]
                       (when-let [re (and (not (contains? items-map "I-1")) (report-items item-id))]
                         (re-find re (str/replace (str title) #"\s+" " "))))
        has (fn [pred] (set (map :item-id (filter pred headings))))
        titled (has #(or (own? %) (str/blank? (:title %))))
        own-titled (has own?)
        ;; with a word of the label of its number
        related? (fn [{:keys [item-id title]}]
                   (boolean (some (set (label-words (items-map item-id))) (label-words title))))
        usual (has (complement report-item?))
        goes-on? #(or (:continued? %) (continued? (:title %)))
        begun (has (complement goes-on?))
        [kept] (reduce (fn [[out current] {:keys [item-id title] :as h}]
                         (cond
                           (and (report-item? h) (usual item-id)) [out current]
                           (and (foreign? h)
                                (or (titled item-id)
                                    (and (lettered-items item-id)
                                         (some-> (titled-item title) own-titled)
                                         (not (related? h)))))
                           (if (contains? (named title) current)
                             [out current]
                             [(conj out (assoc h :item-id nil)) nil])
                           (and (begun item-id) (goes-on? h)) [out current]
                           :else [(conj out h) item-id]))
                       [[] nil] headings)]
    (mapcat (fn [run]
              (if (:item-id (first run))
                (let [best (apply max (map #(:rank % 0) run))
                      [h & more] (filter #(= best (:rank % 0)) run)]
                  [(reduce (fn [h nxt] (if (together? h nxt) nxt (reduced h))) h more)])
                run))
            (partition-by :item-id kept))))

(defn- key-word
  "The start of the first word that tells a label or title from others."
  [label]
  (some->> label label-words first (re-find #"^.{1,6}")))

(defn- titled-as?
  "True when a heading has the first word of one of the labels in its title or,
   as a capitalized word, in :below, the text that begins with the heading."
  [{:keys [title below]} labels]
  (boolean (some (fn [word]
                   (or (str/includes? (str/lower-case (str title)) word)
                       (re-find (re-pattern (str "\\b(?:" (str/capitalize word) "|" (str/upper-case word) ")"))
                                (str below))))
                 (keep key-word labels))))

(defn- item-order
  "[part number letter] of an item id, to compare the places of two items in a
   10-K or 10-Q; nil for the ids of an 8-K, which have no fixed order."
  [item-id]
  (when-let [[_ part number letter] (re-matches #"(?:([IVX]+)-)?(\d{1,2})([A-Z])?" (str item-id))]
    [(get {"I" 1 "II" 2 "III" 3 "IV" 4} part 0) (parse-long number) (str letter)]))

(defn- drop-strays
  "Leaves out the headings that are out of place: the last one of an item (the
   one that counts) stands among other items, such as the \"Item 7\" of a list
   of 8-K reports after item 15, while an earlier one stands where the item
   belongs. A heading with the title of the item stays, since the financial
   statements at the end of a filing may well have a second \"Item 8\"; the
   title is that of items-map, of earlier years or of the heading in place, and
   may stand in :below. One with :mention? is left out all the same. The
   earlier heading must have the section of another item right after it; in a
   table of contents it is followed by another entry."
  [headings items-map]
  (loop [headings (vec headings)]
    (let [id-at (mapv :item-id headings)
          order (mapv item-order id-at)
          last-of (into {} (map-indexed (fn [i id] [id i])) id-at)
          lasts (filter order (vals last-of))
          ;; the last headings that may be strays: not the first of their item,
          ;; and without its title. Several of them must not hide each other
          ;; ("Item 1. Election of Directors", "Item 2. Approval of the Plan").
          doubtful (into #{}
                         (filter (fn [i]
                                   (let [{:keys [item-id mention?] :as h} (headings i)]
                                     (and (some #(= item-id (id-at %)) (range i))
                                          (or mention?
                                              (not (titled-as? h [(items-map item-id) (earlier-labels item-id)])))))))
                         lasts)
          sure (remove doubtful lasts)
          last-sure (into {} (keep-indexed (fn [i id] (when-not (doubtful i) [id i]))) id-at)
          misplaced (fn [i]
                      (count (filter #(and (not= (id-at i) (id-at %))
                                           (= (< % i) (neg? (compare (order i) (order %)))))
                                     sure)))
          stray? (fn [i]
                   (let [{:keys [item-id mention?] :as h} (headings i)]
                     (some #(and (= (id-at %) item-id)
                                 (not= (id-at (inc %)) item-id)
                                 (let [id (id-at (inc %))]
                                   (or (= (inc %) (last-of id)) (= (inc %) (last-sure id))))
                                 (< (misplaced %) (misplaced i))
                                 (or mention?
                                     (not (titled-as? h [(items-map item-id) (earlier-labels item-id)
                                                         (:title (headings %))]))))
                           (range i))))]
      (if-let [i (first (filter stray? (sort > lasts)))]
        (recur (into (subvec headings 0 i) (subvec headings (inc i))))
        headings))))

;;; Filings with item numbers of their own
;;;
;;; Some 10-Ks use the numbers of Form 10-KSB (MD&A is Item 6), and some count
;;; on without an item they leave out: the 10-Ks of early 2010 without Item 4.
;;; The titles tell which items they are.

(def ^:private title-starts
  "How the titles of the 10-K items begin, of any year and also as in Form
   10-KSB: only the letters, in lower case, since a word may be split over
   elements (\"S ecurity\")."
  [["1A" #"riskfactors"]
   ["1B" #"unresolvedstaff"]
   ["1C" #"cybersecurity"]
   ["1" #"(?:descriptionof)?(?:the)?business(?!risk)"]
   ["2" #"(?:descriptionof)?propert(?:y|ies)"]
   ["3" #"legalproceedings"]
   ["4" #"submissions?ofmatters|minesafety"]
   ["5" #"markets?(?:for|price)"]
   ["6" #"selected(?:consolidated|historical)*financial"]
   ["7" #"managements?discussion"]
   ["7A" #"quantitativeandqualitative|qualitativeandquantitative"]
   ["8" #"(?:consolidated)?financialstatements"]
   ["9" #"(?:changesinand)?disagreementswith"]
   ["9A" #"(?:disclosure)?controlsandprocedures"]
   ["9B" #"otherinformation"]
   ["10" #"directors"]
   ["11" #"executivecompensation"]
   ["12" #"securityownership"]
   ["13" #"certainrelationships"]
   ["14" #"principalaccount"]
   ["15" #"exhibits?"]])

(def ^:private other-numbers
  "The items that the last numbers of Form 10-K have also stood for: until 2003
   Item 14 were the exhibits, then for a year the controls."
  {"14" #{"15" "9A" "8"}, "15" #{"14" "8"}, "16" #{"14" "15"}})

(defn- titled-item
  "The id of the 10-K item that a text after an item number is the title of, or
   nil."
  [s]
  (let [s (-> (str/lower-case (str s))
              (str/replace #"^\s*\(t\)" "")
              (str/replace #"[^a-z]+" ""))]
    (some (fn [[id re]] (when (.lookingAt (re-matcher re s)) id)) title-starts)))

(defn- after-item-number
  "What follows the item number in a text that begins with a heading, or nil."
  [s]
  (->> (-> (str s)
           (str/replace #"(?i)^\s*i\s*t\s*e\s*m(?=\s|\d)" "Item")
           (str/replace #"\s+" " "))
       (re-find item-pattern)
       peek))

(defn- contents-size
  "The number of headings before those of the body: before the last run of the
   first item. 0 without a table of contents."
  [headings]
  (let [runs (partition-by :item-id headings)
        first-id (first (sort-by item-order (filter item-order (map :item-id headings))))
        before (->> (reverse runs)
                    (drop-while #(not= first-id (:item-id (first %))))
                    rest)]
    (reduce + 0 (map count before))))

(defn- moved-items
  "Item id in the filing -> usual id, of the items whose titles belong to other
   numbers. titles has the items that the headings of each id name, in document
   order. The last one counts, unless it is that of another id; an item with
   its usual title, or one that the number has also stood for, is left out."
  [titles]
  (let [own? (fn [id] (some #{id} (titles id)))
        names (into {} (for [id (keys titles)
                             :when (not (or (own? id) (some (other-numbers id #{}) (titles id))))
                             :let [named (distinct (remove own? (rseq (titles id))))]
                             :when (seq named)]
                         [id named]))
        {single true several false} (group-by #(= 1 (count (val %))) names)]
    (reduce (fn [moved [id named]]
              (if-let [n (first (remove (set (vals moved)) named))]
                (assoc moved id n)
                moved))
            (into {} (map (fn [[id [n]]] [id n])) single)
            several)))

(defn- displaced-pair?
  "True when a heading has the title of an item whose own number is that of a
   third item, or of the first one: two items that swap their numbers, or
   \"Item 12. Certain Relationships\" before \"Item 13. Exhibits\". One wrong
   number explains the other then. titles as in moved-items."
  [titles]
  (let [own? (fn [id] (some #{id} (titles id)))
        ;; number -> the items it stands for by mistake
        others (into {} (map (fn [[id named]]
                               [id (remove #(or (own? %) (contains? (other-numbers id #{}) %)) named)]))
                     titles)]
    (boolean (some (fn [named] (some #(seq (others %)) named)) (vals others)))))

(defn- renumbering
  "Item id in the filing -> usual id, for headings of a 10-K (with :item-id
   and :named, the item of the title) that belong to other numbers, else nil.
   The MD&A must be one of the moved items, or there must be three, or two that
   belong together (displaced-pair?); one number may be a mistake. An item without a known title keeps its number, or, when
   that is taken, moves as far as the item before it. nil also when two items
   would get the same id, and for the numbers of Form 10-Q, whose Item 2 is the
   MD&A."
  [headings]
  (let [titles (reduce (fn [m {:keys [item-id named]}]
                         (update m item-id (fnil into []) (when named [named])))
                       {} (filter #(item-order (:item-id %)) headings))
        moved (moved-items titles)]
    (when (and (or (some #{"7"} (vals moved)) (<= 3 (count moved)) (displaced-pair? titles))
               (not= "7" (moved "2")))
      (let [;; Item 14 are the exhibits, but another item is the 14 now
            moved (loop [moved moved]
                    (if-let [id (some #(when (and (not (moved %)) (some (other-numbers % #{}) (titles %))) %)
                                      (vals moved))]
                      (recur (assoc moved id (peek (titles id))))
                      moved))
            taken (set (vals moved))
            number #(second (item-order %))
            shifted (fn [id]
                      (when-let [before (last (sort-by item-order (filter #(neg? (compare (item-order %) (item-order id)))
                                                                          (keys moved))))]
                        (str (+ (number id) (- (number (moved before)) (number before)))
                             (peek (item-order id)))))
            ids (into {} (for [id (keys titles)]
                           [id (or (moved id) (if (taken id) (shifted id) id))]))]
        (when (and (every? some? (vals ids)) (apply distinct? (vals ids)))
          ids)))))

(defn- renumber
  "The headings with the usual ids of their items; the number in the filing,
   when it is another one, is :original-id. Only for the 10-K. The body may have
   other numbers than the table of contents. In a filing with numbers of its
   own, a heading whose number is used twice goes by its title, when no other
   number of the body has that. headings have :below, the text that begins with
   the heading."
  [headings items-map]
  (if-not (= items-10k items-map)
    headings
    (let [headings (mapv (fn [{:keys [title below] :as h}]
                           (assoc h :named (or (titled-item title) (titled-item (after-item-number below)))))
                         headings)
          [contents body] (split-at (contents-size headings) headings)
          all-ids (renumbering headings)
          body-ids (or all-ids (when (seq contents) (renumbering body)))
          numbers-of (update-vals (group-by :named body) #(set (map :item-id %)))
          with-id (fn [{:keys [item-id] :as h} id]
                    (cond-> h (not= id item-id) (assoc :item-id id :original-id item-id)))]
      (if-not body-ids
        headings
        (let [contents-ids (or all-ids (renumbering contents) {})]
          (into (mapv #(with-id % (contents-ids (:item-id %) (:item-id %))) contents)
                (map (fn [{:keys [item-id named] :as h}]
                       (with-id h (if (and named (item-order item-id)
                                           (= #{item-id} (numbers-of named))
                                           (not (contains? (other-numbers item-id #{}) named)))
                                    named
                                    (body-ids item-id item-id)))))
                body))))))

(defn- within-sentence?
  "True for a <span>, or an element of emphasis such as <b>, with other text
   before it in the same paragraph, such as the \"Item 1\" of \"see <span>Item
   1</span>. Business\": a cross-reference, not a heading. pieces are those of
   edgar.text/pieces. A bullet, a number or a PART heading may stand before a
   heading."
  [pieces flat-nodes idx]
  (let [node (nth flat-nodes idx)]
    (when (or (= :span (:tag node)) (inline-tags (:tag node)))
      (when-let [i (first (filter #(nth pieces %) (range idx (+ idx (subtree-node-count node)))))]
        (when (< (first (nth pieces i)) 2)
          (loop [j (dec i), before ""]
            (let [[break text] (when-not (neg? j) (nth pieces j))]
              (cond
                (or (neg? j) (< 200 (count before)) (and break (< 1 break)))
                (boolean (re-find #"\p{L}" (str/replace (str text before) #"(?i)^\W*part\s+[IVX]+\b" "")))
                :else (recur (dec j) (str text before))))))))))

(defn- cut-off-id?
  "True for a heading that is only the start of the element around it, prev,
   and so has a part of its number: the first element of
   \"<p><span>Item 1</span><span>6. Form 10-K Summary</span></p>\"."
  [prev {:keys [item-id title node-index]} flat-nodes]
  (and prev
       (str/blank? title)
       (not= item-id (:item-id prev))
       (str/starts-with? (:item-id prev) item-id)
       (< node-index (+ (:node-index prev) (subtree-node-count (nth flat-nodes (:node-index prev)))))
       (every? #(or (not (string? %)) (str/blank? (text/node-text %)))
               (subvec flat-nodes (:node-index prev) node-index))))

(defn- text-from
  "The first n characters of the text from the node at idx on."
  [flat-nodes idx n]
  (loop [nodes (seq (subvec flat-nodes idx)), out ""]
    (if (and nodes (< (count out) n))
      (recur (next nodes) (if (string? (first nodes)) (str out " " (text/node-text (first nodes))) out))
      (subs out 0 (min n (count out))))))

(defn- blank-between?
  "True when the nodes from start up to end have no text."
  [flat-nodes start end]
  (every? #(or (not (string? %)) (str/blank? (text/node-text %)))
          (subvec flat-nodes start end)))

(defn- listed-mention?
  "True for what follows an item number at the start of a paragraph that
   lists items in a sentence: \"Item 1A, “Risk Factors,” and Item 2,
   “Properties,” includes information relating to ...\"."
  [after-number]
  (boolean (and (re-find #"^\s*," after-number)
                (re-find #"(?i)\bitems?\s+\d" after-number)
                (re-find #"(?:\s\p{Ll}{2,}){4}" after-number))))

(defn- second-half?
  "True for a heading right after one of another item whose title ends in
   \"and\": the second half of \"Item 1. Description of Business and\" / \"Item
   1A. Risk Factors\", one heading over two items. prev is the heading before
   it."
  [prev {:keys [item-id node-index]} flat-nodes]
  (boolean (and prev
                (:open? prev)
                (not= item-id (:item-id prev))
                (let [end (+ (:node-index prev) (subtree-node-count (nth flat-nodes (:node-index prev))))]
                  (and (<= end node-index) (blank-between? flat-nodes end node-index))))))

(def ^:private numbered-no
  "The start of a heading that writes \"Item No. 1\"."
  #"(?i)^\s*item\.?\s+no\b")

(defn- own-title?
  "True when title has the first word of the label of the item, of this year or
   an earlier one."
  [item-id title items-map]
  (titled-as? {:title title} [(get items-map item-id) (earlier-labels item-id)]))

(defn- part-by-title
  "The part of a 10-Q that the heading of an item belongs to, part being the
   one of the last PART heading. Many 10-Qs have \"PART I\" only in their table
   of contents, and go from there straight to the financial statements: \"Item
   2. Management's Discussion and Analysis\" then comes after the \"PART II\" of
   the contents. So when the title is that of the item with this number in the
   other part, and not that of the item in this one, the other part counts."
  [part id title items-map]
  (let [number (normalize-item-id id)
        titled? (fn [p] (let [item-id (with-part number p)]
                          (and (items-map item-id) (own-title? item-id title items-map))))]
    (or (when-not (or (str/blank? title) (and part (titled? part)))
          (first (filter titled? (remove #{part} ["I" "II"]))))
        part)))

(def ^:private business-title
  #"(?i)(?:description\s+of\s+)?(?:(?:the|our)\s+)?business\.?")

(defn- part-one-item
  "The boundary of Item 1 in a filing that has no heading for it, or only an
   entry in a list of items: it begins at the PART I heading, when the next
   item after that is 1A, 1B or 2, no other PART heading stands between them
   (as in a table of contents) and there are 1,500 characters of text. The
   first such heading counts, since page headers may repeat it. The title is
   \"Business\" when the filing says so there, else blank. part-headings are
   {:node-index :part :text} of the PART headings in document order. nil when
   there is none. find-item-boundaries leaves it out for a filing whose table
   of contents names Item 1 in several places, between other items (Entergy)."
  [boundaries part-headings flat-nodes]
  (let [item-1 (first (filter #(= "1" (:item-id %)) boundaries))
        size (fn [start end]
               (reduce (fn [n i]
                         (let [node (nth flat-nodes i)]
                           (cond
                             (<= 1500 n) (reduced n)
                             (string? node) (+ n (count (str/trim node)))
                             :else n)))
                       0 (range start end)))
        subtree-end #(+ % (subtree-node-count (nth flat-nodes %)))]
    (when (or (nil? item-1) (zero? (:rank item-1 2)))
      (some (fn [[{:keys [node-index part text]} later]]
              (let [nxt (first (filter #(< node-index (:node-index %)) boundaries))
                    start (subtree-end node-index)]
                (when (and (= "I" part)
                           nxt
                           (#{"1A" "1B" "2"} (:item-id nxt))
                           (or (nil? item-1) (< (:node-index item-1) node-index))
                           (not-any? #(and (not= "I" (:part %)) (< (:node-index %) (:node-index nxt))) later)
                           (<= 1500 (size start (:node-index nxt))))
                  (let [own (second (re-find #"(?i)^\s*part\s+I\b[\s.,:;\-–—]*(\S.*)$" (str/replace text #"\s+" " ")))
                        below (first (filter #(let [node (nth flat-nodes %)]
                                                (and (string? node) (not (str/blank? (text/node-text node)))))
                                             (range start (:node-index nxt))))
                        below-title (some->> below (nth flat-nodes) text/node-text str/trim (re-matches business-title))]
                    (cond
                      (and own (re-matches business-title own))
                      {:item-id "1" :title (clean-title own) :node-index node-index :body-start start :rank 2}
                      below-title
                      {:item-id "1" :title (clean-title below-title) :node-index node-index :body-start (inc below) :rank 2}
                      :else
                      {:item-id "1" :title "" :node-index node-index :body-start start :rank 2})))))
            (map vector part-headings (rest (iterate rest part-headings)))))))

(declare title-case?)

(defn- title-of-item
  "The id of the 10-K item that a text is the title of, and nothing more: the
   heading \"RISK FACTORS\" of a filing that does not write \"Item 1A.\" before
   it. For Item 1 the text must be \"Business\" alone, since many headings begin
   with that word."
  [s]
  (let [s (str/trim (str/replace s #"\s+" " "))]
    (when (and (< 3 (count s) 170)
               (title-case? s)
               (not (re-find #"\p{Ll}{2}[.;:]\s+\p{L}|\d\s*$" s)))
      (when-let [id (titled-item s)]
        (when (or (not= "1" id) (re-matches business-title s))
          id)))))

(defn- title-words
  "The words of a title in lower case, to compare titles: without \"the\" and
   the possessive, with one word for the owners of the company and with
   \"operation\" for \"operations\", since filings write both."
  [s]
  (->> (-> (str/lower-case (str s))
           (str/replace #"['’]s\b" "")
           (str/replace #"shareholder|shareowner|stockholder" "stockholder")
           (str/replace #"\boperations\b" "operation"))
       (re-seq #"[a-z]+")
       (remove #{"the"})
       vec))

(def ^:private long-titles
  "The full titles of items that often run over two lines, of any year and
   form, as their words (title-words)."
  (mapv title-words
        ["market for registrant's common equity, related stockholder matters and issuer purchases of equity securities"
         "market for registrant's common equity and related stockholder matters"
         "market for common equity and related stockholder matters"
         "management's discussion and analysis of financial condition and results of operations"
         "management's discussion and analysis of results of operations and financial condition"
         "management's discussion and analysis or plan of operation"
         "quantitative and qualitative disclosures about market risk"
         "changes in and disagreements with accountants on accounting and financial disclosure"
         "directors, executive officers and corporate governance"
         "directors and executive officers of the registrant"
         "directors, executive officers, promoters and control persons; compliance with section 16(a) of the exchange act"
         "security ownership of certain beneficial owners and management and related stockholder matters"
         "certain relationships and related transactions, and director independence"
         "exhibits, financial statement schedules, and reports on form 8-k"
         "unregistered sales of equity securities and use of proceeds"
         "submission of matters to a vote of security holders"]))

(defn- continues-title?
  "True when line is the next line of a title: with the last two words of the
   title, its words stand next to each other in one of the long-titles
   (\"RELATED STOCKHOLDER\" / \"MATTERS\")."
  [title line]
  (let [before (take-last 2 (title-words title))
        run (concat before (title-words line))]
    (boolean (and (< (count line) 120)
                  (= 2 (count before))
                  (< 2 (count run))
                  (some (fn [words] (some #(= run %) (partition (count run) 1 words)))
                        long-titles)))))

(defn- text-size
  "The number of characters of text in the nodes from start to end, counted up
   to limit."
  [flat-nodes start end limit]
  (reduce (fn [n i]
            (let [node (nth flat-nodes i)]
              (cond
                (<= limit n) (reduced n)
                (string? node) (+ n (count (str/trim node)))
                :else n)))
          0 (range start end)))

(defn- longest-in-order
  "The longest run of headings whose items follow each other in the order of
   the form, as a vector, for each heading that such a run can begin with, in
   document order. After a heading comes the first later one that keeps the run
   as long as it can be, so a heading that stands again further down, within
   its section, does not count."
  [headings]
  (let [headings (vec headings)
        n (count headings)
        order (mapv (comp item-order :item-id) headings)
        after? (fn [i j] (neg? (compare (order i) (order j))))
        ;; the length of the longest run that begins at each heading
        length (reduce (fn [length i]
                         (assoc length i (inc (reduce max 0 (for [j (range (inc i) n) :when (after? i j)]
                                                              (length j))))))
                       (vec (repeat n 0))
                       (range (dec n) -1 -1))
        longest (reduce max 0 length)]
    (for [start (range n) :when (= longest (length start))]
      (loop [run [(headings start)], i start]
        (if-let [j (first (filter #(and (after? i %) (= (length %) (dec (length i)))) (range (inc i) n)))]
          (recur (conj run (headings j)) j)
          run)))))

(defn- title-headings
  "The boundaries of a 10-K whose headings are the titles of the items alone,
   \"BUSINESS\", \"RISK FACTORS\", \"PROPERTIES\", without \"Item\" and a number:
   short elements that are such a title (title-of-item), the longest run of
   them in the order of the items. A table of contents is such a run too, so
   half of the sections must have 300 characters of text, and the first run
   that does counts. nil when there are fewer than five."
  [flat-nodes]
  (let [end-of #(+ % (subtree-node-count (nth flat-nodes %)))
        candidates (reduce (fn [out [idx node]]
                             (let [prev (peek out)]
                               (if (and (map? node)
                                        (or (heading-tags (:tag node)) (inline-tags (:tag node)))
                                        ;; not an element within the heading before
                                        (not (and prev (< idx (:body-start prev)))))
                                 (let [whole (leading-text node 200)]
                                   (if-let [id (title-of-item whole)]
                                     (let [title (str/trim (str/replace whole #"\s+" " "))
                                           ;; the second line of the title, in an element of its own
                                           below (first (filter #(let [node (nth flat-nodes %)]
                                                                   (and (string? node) (not (str/blank? (text/node-text node)))))
                                                                (range (end-of idx) (min (count flat-nodes) (+ (end-of idx) 30)))))
                                           line (some->> below (nth flat-nodes) text/node-text str/trim)
                                           more? (and line (continues-title? title line))]
                                       (conj out {:item-id id
                                                  :title (clean-title (str/replace (cond-> title more? (str " " line)) #"\s+" " "))
                                                  :node-index idx
                                                  :body-start (if more? (inc below) (end-of idx))
                                                  :rank 2}))
                                     out))
                                 out)))
                           []
                           (map-indexed vector flat-nodes))
        enough? (fn [run]
                  (and (<= 5 (count run))
                       (<= (count run)
                           (* 2 (count (filter (fn [[a b]]
                                                 (<= 300 (text-size flat-nodes (:body-start a)
                                                                    (:node-index b (count flat-nodes)) 300)))
                                               (partition-all 2 1 run)))))))]
    (first (filter enough? (longest-in-order candidates)))))

(def ^:private bracket-heading
  "A heading with the item behind its title: \"Risk Factors (Item 1A)\". Group
   1 is the title, group 2 the number."
  #"(?i)^(\S.{2,160}?)\s*\((?:part\s+[IVX]+\s*,?\s*)?item\s+(\d{1,2}[A-C]?)\)$")

(defn- bracket-headings
  "The boundaries of a filing that names the item behind the title of each
   heading, \"Management's Discussion and Analysis of Financial Condition and
   Results of Operations (Item 2)\": short elements that are such a heading and
   have the title of the item, the last one of each item, since the table of
   contents has them too. With parts? the PART headings count as in
   find-item-boundaries. nil when there are fewer than three."
  [flat-nodes {:keys [parts? items-map]}]
  (let [end-of #(+ % (subtree-node-count (nth flat-nodes %)))
        found (:out
               (reduce (fn [{:keys [part out] :as acc} [idx node]]
                         (let [prev (peek out)
                               ;; an element within the heading before: the innermost one counts,
                               ;; since the one around it may begin with a link to the contents
                               inside? (and prev (< idx (:body-start prev)))
                               acc (cond-> acc inside? (update :out pop))]
                           (if-not (and (map? node)
                                        (or (heading-tags (:tag node)) (inline-tags (:tag node))))
                             (cond-> acc inside? (update :out conj prev))
                             (let [whole (str/trim (str/replace (leading-text node 200) #"\s+" " "))
                                   [_ title number] (re-find bracket-heading whole)
                                   item-id (when number
                                             (cond-> (normalize-item-id number) parts? (with-part part)))
                                   part-m (when (< (count whole) 100) (re-find part-pattern whole))]
                               (cond
                                 (and item-id (own-title? item-id title items-map))
                                 (update acc :out conj {:item-id item-id
                                                        :title (clean-title title)
                                                        :node-index idx
                                                        :body-start (end-of idx)
                                                        :rank 2})
                                 inside? (update acc :out conj prev)
                                 part-m (assoc acc :part (str/upper-case (nth part-m 1)))
                                 :else acc)))))
                       {:part nil :out []}
                       (map-indexed vector flat-nodes)))
        last-of-each (vals (reduce (fn [m h] (assoc m (:item-id h) h)) {} found))]
    (when (<= 3 (count last-of-each))
      (sort-by :node-index last-of-each))))

(defn- contents-only?
  "True when the boundaries are the entries of a table of contents, or there
   are none: every section but the last has under 150 characters of text."
  [boundaries flat-nodes]
  (every? (fn [[a b]] (< (text-size flat-nodes (:body-start a) (:node-index b) 150) 150))
          (partition 2 1 boundaries)))

(defn- find-item-boundaries
  "Returns a seq of {:item-id :title :node-index :body-start} sorted by
   :node-index. Page headers and headings with another item's title do not
   count (see tidy-headings; the latter may stay as a boundary without an
   :item-id). Deduplicates by taking the *last* match per item-id to skip
   TOC entries, unless that one is out of place (see drop-strays). A match in a
   larger table (an exhibit list) only counts when the item has no other, and
   one in a list of items (a table of contents, a cross-reference index at the
   end) comes last (see mark-tables).

   :body-start is where the section body begins in the flat node sequence.
   For a genuine heading node (short text) the heading's own subtree is
   skipped so its text is not repeated at the start of the body; when the
   matching node is a large wrapper that contains the whole section, only
   the node itself is skipped.

   A heading may also be an element of emphasis (<b>, <font>) that no other
   heading is around, or a table row with \"Item\" and the number in two cells
   (split-row?), and a PART heading may stand before it in the same element
   (\"PART I, Item 1. Business\"). A paragraph that lists items in a sentence
   is none (listed-mention?), and of one heading over two items the first
   counts (second-half?).

   With :parts? true (10-Q), the most recent \"PART I\"/\"PART II\" heading
   is tracked and item ids are prefixed with it (\"I-2\", \"II-1A\"), so the
   Part I and Part II items that share a number both survive; a heading with
   the title of the other part's item belongs to that part (see
   part-by-title). :items-map
   (the form's item labels) helps resolve-letter-suffix read glued all-caps
   headings; in a 10-K whose numbers are not the usual ones, :item-id is the
   usual one and :original-id that of the filing (see renumbering). With :pieces,
   the text pieces of the nodes, mentions of an item or part within a sentence
   are left out (see within-sentence?). In a 10-K or 10-KSB without a heading
   for Item 1, the item begins at the PART I heading (see part-one-item). In
   a filing with no heading of an item outside its table of contents, the
   headings may have the item behind the title (see bracket-headings), or, in a
   10-K, be the titles of the items alone (see title-headings)."
  ([flat-nodes] (find-item-boundaries flat-nodes {}))
  ([flat-nodes {:keys [parts? items-map pieces]}]
   (let [{candidates :out part-headings :parts}
         (reduce
          (fn [{:keys [part out] :as acc} [idx node]]
            (if-not (and (map? node)
                         (or (heading-tags (:tag node)) (inline-tags (:tag node)) (= :tr (:tag node)))
                         ;; most elements begin with other words: look at the first ones only
                         (re-find #"(?i)^\s*(?:i\s*tem|part\s)" (leading-text node 6))
                         (or (not= :tr (:tag node)) (split-row? node)))
              acc
              (let [whole (str/trim (leading-text node 500))
                    [text prefix-part] (item-start whole)
                    ;; only in a heading: a larger element has the heading in it
                    [text prefix-part] (if (and prefix-part (<= 200 (count whole)))
                                         [whole nil]
                                         [text prefix-part])
                    mention? (fn [] (and pieces (within-sentence? pieces flat-nodes idx)))
                    part-m (when (and (not prefix-part) (< (count whole) 100))
                             (when-let [m (re-find part-pattern whole)]
                               (when-not (mention?) m)))
                    ;; a heading alone in its element: a line break of the source is a
                    ;; space ("ITEM 7. PLAN\nOF OPERATION")
                    text (cond-> text (< (count whole) 200) (str/replace #"\s+" " "))
                    m (re-matcher item-pattern text)
                    [id title] (when (.find m) (heading-id+title m items-map))
                    part (cond
                           (not parts?) part
                           prefix-part prefix-part
                           (and id items-map (not part-m)) (part-by-title part id title items-map)
                           :else part)
                    ;; the title over line breaks in the source, where item-pattern stops
                    after-number (when id
                                   (str (peek (re-find item-pattern (str/replace text #"\s+" " ")))))
                    item-id (when id
                              (cond-> (normalize-item-id id)
                                parts? (with-part part)))
                    title (some-> title clean-title)
                    found (when (and id
                                     (not part-m)
                                     ;; "Part II, Item 7.B.I." in a table of references, "Part I,
                                     ;; Item 1 is continued on page 188."
                                     (not (and prefix-part
                                               (not (str/blank? title))
                                               (not (own-title? item-id title (or items-map {})))))
                                     ;; "Item No. 1" of the matters put to a vote
                                     (not (and (re-find numbered-no text)
                                               (not (own-title? item-id title (or items-map {}))))))
                            {:item-id item-id
                             :title title
                             :continued? (continued? (subs after-number 0 (min 60 (count after-number))))
                             :open? (boolean (re-find #"(?i)(?:\sand|&)\s*$" after-number))
                             :prefixed? (some? prefix-part)
                             :node-index idx
                             :body-start (if (< (count text) 200)
                                           (+ idx (subtree-node-count node))
                                           (inc idx))})
                    prev (peek out)]
                (cond
                  part-m (cond-> (update acc :parts conj {:node-index idx
                                                          :part (str/upper-case (nth part-m 1))
                                                          :text whole})
                           parts? (assoc :part (str/upper-case (nth part-m 1))))
                  (and found
                       (not (cut-off-id? prev found flat-nodes))
                       (not (listed-mention? after-number))
                       (not (second-half? prev found flat-nodes))
                       ;; an element of emphasis within a heading that is found already
                       (not (and (inline-tags (:tag node))
                                 prev
                                 (= (:item-id prev) (:item-id found))
                                 (blank-between? flat-nodes (:node-index prev) idx)))
                       (not (mention?)))
                  (-> acc (assoc :part part) (update :out conj found))
                  :else acc))))
          {:part nil :out [] :parts []}
          (map-indexed vector flat-nodes))
         candidates (renumber (map #(assoc % :below (text-from flat-nodes (:node-index %) 250)) candidates)
                              items-map)
         {listed true headings false}
         (->> (mark-tables candidates flat-nodes)
              (map #(table-heading % flat-nodes))
              (group-by (comp zero? :rank)))
         ;; one heading found twice: no text between the two, or only the PART heading
         no-text-between? (fn [a b]
                            (or (blank-between? flat-nodes (:node-index a) (:node-index b))
                                (and (:prefixed? a)
                                     (< (:node-index b)
                                        (+ (:node-index a) (subtree-node-count (nth flat-nodes (:node-index a))))))))
         {ends true starts false}
         (group-by (comp nil? :item-id)
                   (tidy-headings headings (or items-map {}) no-text-between?))
         {best true others false} (group-by #(= 2 (:rank %)) starts)
         starts (concat (drop-strays best (or items-map {}))
                        others)
         ;; keep last occurrence of each item-id (body heading, not TOC)
         boundaries (->> (concat listed (sort-by (juxt :rank :node-index) starts))
                         (reduce (fn [acc x] (assoc acc (:item-id x) x)) {})
                         vals
                         (concat ends)
                         (sort-by :node-index))
         ;; a list of contents that comes back to Item 1 after other items: the
         ;; filing has an order of its own, and what follows PART I is not one item
         scattered? (some (fn [in-table]
                            (< 1 (count (filter #(= "1" (:item-id (first %))) (partition-by :item-id in-table)))))
                          (vals (group-by :table listed)))
         part-one (when (and (not parts?) (not scattered?) (contains? items-map "1") (contains? items-map "2"))
                    (part-one-item boundaries part-headings flat-nodes))
         contents-only? (delay (contents-only? boundaries flat-nodes))
         bracketed (when (and (seq items-map) @contents-only?)
                     (bracket-headings flat-nodes {:parts? parts? :items-map items-map}))
         titled (when (and (not bracketed) (= items-10k items-map) @contents-only?)
                  (title-headings flat-nodes))]
     (cond
       bracketed bracketed
       titled titled
       part-one (sort-by :node-index (conj (remove #(= "1" (:item-id %)) boundaries) part-one))
       :else boundaries))))

(defn- prose-positions
  "The positions in the flat node sequence of the text pieces in table rows
   that hold sentences (edgar.text/prose-row?). The rows of a table within a
   cell are judged on their own."
  [pieces flat-nodes]
  (let [kept (java.util.BitSet.)]
    (letfn [(walk [i cells]             ; cells: those of the row around, each a list of positions
              (let [{:keys [tag content] :as node} (nth flat-nodes i)]
                (if-not (map? node)
                  (do (when (and cells (nth pieces i) (seq @cells))
                        (.add ^java.util.ArrayList (peek @cells) i))
                      (inc i))
                  (let [cells (case tag
                                :table nil
                                :tr (atom [])
                                cells)]
                    (when (and cells (#{:td :th} tag))
                      (swap! cells conj (java.util.ArrayList.)))
                    (let [end (reduce (fn [i _] (walk i cells)) (inc i) content)]
                      (when (and (= :tr tag)
                                 (text/prose-row? (map (fn [cell] (str/join " " (map #(second (nth pieces %)) cell))) @cells)))
                        (doseq [cell @cells, i cell] (.set kept (int i))))
                      end)))))]
      (walk 0 nil))
    kept))

(defn- blank-tables
  "The text pieces of the flat node sequence (edgar.text/pieces) with those
   inside a table replaced by nil, except in tables around one of the
   boundaries: a heading set as a table, or a table that lays out the filing
   itself. Tables nested in those are judged on their own. Rows that hold
   sentences stay: some filings set all of their text in tables. Positions do
   not change."
  [pieces flat-nodes boundaries]
  (let [heading? (fn [{:keys [start end]}]
                   (some #(< start (:node-index %) end) boundaries))
        ^java.util.BitSet prose (prose-positions pieces flat-nodes)]
    (reduce (fn [pieces {:keys [start end]}]
              (reduce (fn [pieces i]
                        (cond-> pieces
                          (and (nth pieces i) (not (.get prose (int i)))) (assoc i nil)))
                      pieces (range start end)))
            pieces
            (remove heading? (table-spans flat-nodes)))))

;;; Titles
;;;
;;; A heading may be split over several elements or lines, and the one found
;;; above may only have its beginning: "Item 1A." in one <span> and "Risk
;;; Factors" in the next, or a page header "Item 1A" right before the heading
;;; itself. The title is therefore completed from the text that follows.

(defn- dangling?
  "True for a title that stops in the middle: \"Controls and\"."
  [title]
  (boolean (re-find #"(?i)(?:(?:^|\s)(?:and|&|of|the|to|for|a|in|on|with|by|or|about)|,)$" title)))

(defn- prose-start?
  "True for a text that begins like a sentence, not like a title."
  [s]
  (boolean (re-find #"(?i)^(?:the|in|see|we|our|none|not|there|this|these|as|for|information|omitted|incorporated)\b" s)))

(defn- title-case?
  "True when the longer words of a text begin with a capital letter."
  [s]
  (let [words (re-seq #"\p{L}[\p{L}'’]*" s)]
    (and (seq words)
         (every? #(or (< (count %) 5) (Character/isUpperCase ^char (first %))) words))))

(defn- title-part
  "The part of a line that can belong to a title: up to the end of its first
   sentence, without a page number at the end (table of contents)."
  [line]
  (-> (or (re-find #"^.*?\p{L}{3}[)\]]?[.:](?=\s+\S)" line) line)
      (str/replace #"(?:\s*\.{3,}.*|\s+-?(?:[A-Z]-)?\d{1,3}-?|\s*\*)?\s*$" "")))

(defn- line-at [s pos] (re-find #"^[^\n]*" (subs s pos)))

(defn- title-end
  "The position in s after title, which begins at start or after white space
   there; white space may differ. nil when s has another text there."
  [^String s start title]
  (loop [i start, title (seq (str/replace title #"[\s\u00A0]+" ""))]
    (cond
      (nil? title) i
      (>= i (count s)) nil
      (Character/isWhitespace (.charAt s i)) (recur (inc i) title)
      (= (.charAt s i) (first title)) (recur (inc i) (next title))
      :else nil)))

(defn- begin-title
  "The title, up to its end or the end of the line, that begins at pos in s,
   or nil. On the line of the item number it must look like a title; on a
   later one it must begin like the label of the item, or be \"[Reserved]\"."
  [s pos label]
  (let [part (title-part (line-at s pos))
        same-line? (not (re-find #"\n\s*$" (subs s 0 pos)))
        word #(some->> (label-words %) first (re-find #"^.{1,6}"))
        labelled? (and label (= (word part) (word label)))]
    (when (and (<= 1 (count part) 200)
               (not (prose-start? part))
               (or labelled?
                   (re-matches #"(?i)[\[(]?(?:removed and )?reserved[\])]?\.?" part)
                   (and same-line? (title-case? part))))
      part)))

(defn- more-title
  "The text at pos in s, white space included, that continues title, or nil:
   the rest of a word, what a title that stops in the middle needs, missing
   words of the item's label, the next words of its full title
   (continues-title?), or a second line in lower case."
  [s pos title label]
  (let [line (line-at s pos)
        known #(count (filter (set (label-words %)) (distinct (label-words label))))]
    (if (str/blank? line)
      (when-let [[_ space nxt] (re-find #"^(\s*?\n[^\S\n]*)(\S[^\n]*)" (subs s pos))]
        (let [part (title-part nxt)]
          (when (and (< (count part) 120)
                     (not (re-find #"[.:]$" title))
                     (not (str/starts-with? part "("))
                     (or (and (dangling? title) (or (title-case? part) (re-find #"^\p{Ll}" part)))
                         (continues-title? title part)
                         (and (not (str/includes? space "\n\n"))
                              (or (re-find #"^\p{Ll}{2,}\s" part)
                                  (and (title-case? part) (> (known (str title " " part)) (known title)))))))
            (str space part))))
      (let [part (title-part line)
            cut? (and (re-find #"\p{L}$" title) (re-find #"^[\p{L}'’]" line))]
        (cond
          (str/blank? part) nil
          (and (<= (+ (count title) (count part)) 200)
               (or cut?
                   (dangling? title)
                   (and (title-case? part) (> (known (str title part)) (known title)))))
          part
          cut? (re-find #"^[\p{L}'’]+" line))))))

(defn- after-number
  "The position after \"Item 1A.\", and a dash there, when a heading of the
   item is at pos in s, after a PART heading perhaps; else nil."
  [s pos item-id items-map]
  (let [bare #(str/replace % #"^[IVX]+-" "")
        pos (+ pos (count (re-find #"(?i)^\s*part\s+[IVX]+\b[\s.,:;\-–—]*(?=item(?:\b|\d))" (subs s pos))))
        m (re-matcher item-pattern (subs s pos))]
    (when (.find m)
      (let [[id title] (heading-id+title m items-map)]
        (when (= (bare item-id) (bare (normalize-item-id id)))
          (let [end (- (+ pos (.end m 2)) (count title))]
            (+ end (count (re-find #"^[ \t]*[\-–—][ \t\-–—]*(?=\w)" (subs s end))))))))))

(defn- later-title
  "The first heading of the item within its text that has a title, for a
   section that begins with an empty page header (\"Item 1\") and a note before
   the heading itself: {:title :text}, the text being what follows the heading
   when that is near the start, else all of it. number is the one in the
   heading."
  [text item-id number items-map]
  (let [m (re-matcher #"(?im)^item(?:\b|\d)[^\n]*" text)]
    (loop []
      (when (.find m)
        (let [line (.group m)
              pos (after-number line 0 number items-map)
              title (when pos (begin-title line pos (items-map item-id)))]
          (if title
            {:title title
             :text (if (< (.start m) 3000)
                     (str/trim (subs text (+ (.start m) pos (count title))))
                     text)}
            (recur)))))))

(def ^:private remark
  "What may follow a title on its line without being part of it: \"None\",
   \"Not applicable\", a note or pages of a cross-reference index, dots."
  (re-pattern (str "(?:(?<=[\\s.:;)\\]*\\-–—])(?:(?i:\\(?(?:none|not\\s+applicable|n/a|not\\s+required|omitted)\\b(?!\\s+of\\b)"
                   "|\\(?(?:see\\s+)?notes?\\s+\\d|\\(?(?:on\\s+)?pages?(?=\\s+[\\dF]|\\s*$))"
                   "|(?:\\d{1,3}\\s*[-–]\\s*\\d{1,3}[\\s,]*)+$))"
                   "|\\s*\\.{4,}\\s*|\\s{3,}(?=[A-Z\\d-]*\\d\\s*$)")))

(defn- body-line?
  "True for a line after a title that belongs to the section: a sentence or
   the first entry of a list."
  [line]
  (boolean (or (re-find #"^\(?(?:[a-z]|\d{1,2})[).]\s" line)
               (and (re-find #"^[“\"(]?\p{Lu}" line)
                    (not (title-case? line))
                    (< 3 (count (re-seq #"\p{L}+" line)))))))

(defn- title-cut
  "Where the section begins when the title from start to end in s has some of
   it: [end-of-title start-of-text], else nil. Filings set a short section
   in one line or element with its heading: \"Unresolved Staff Comments.
   None\"."
  [s start end item-id label]
  (let [region (subs s start end)
        words (set (label-words label))
        known #(count (filter words (distinct (label-words %))))
        m (re-matcher remark region)
        at-remark (when (and (.find m) (re-find #"\p{L}{4}" (subs region 0 (.start m))))
                    [(.start m) (if (re-find #"\w" (.group m)) (.start m) (.end m))])
        b (re-matcher #"\s*\n\s*|(?<=\p{L}{3}[)\]]?[.:])\s*(?=\S)" region)
        at-break (loop []
                   (when (.find b)
                     (let [before (str/trim (subs region 0 (.start b)))
                           line (line-at s (+ start (.end b)))]
                       (if (and (pos? (known before))
                                (= (known before) (known region))
                                (not (dangling? before))
                                (< (.end b) (count region))
                                (or (body-line? line)
                                    ;; the titles of 8-K items are fixed
                                    (and (re-find #"\.\d\d$" item-id)
                                         (= (known before) (count words)))))
                         [(.start b) (.end b)]
                         (recur)))))]
    (when-let [[a b] (first (sort-by first (remove nil? [at-remark at-break])))]
      [(+ start a) (+ start b)])))

(defn- complete-title
  "Reads the title of an item again from s, the text of the document from its
   heading on. Returns {:title :end}, end being the position in s where the
   section begins, or nil when it is not in s. :end is left out when title,
   the one found first, has the right words, but not when wrapper? is true:
   the element of the heading has the section too. number is the one in the
   heading."
  [s title item-id number items-map wrapper?]
  (let [first-word #(first (label-words %))
        labels (remove nil? [(items-map item-id) (when (items-map item-id) (earlier-labels item-id))])
        start (after-number s 0 number items-map)
        ;; an empty heading, then the heading itself
        begin (when (and start (str/blank? title))
                (last (take 4 (take-while some? (iterate #(after-number s % number items-map) start)))))
        label (let [line (some->> (or begin start) (subs s) str/triml (re-find #"^[^\n]*"))]
                (or (first (filter #(= (first-word %) (first-word line)) labels)) (first labels)))
        [found end] (if begin
                      (when-let [t (begin-title s begin label)] [t (+ begin (count t))])
                      (when-let [end (and start (title-end s start title))] [title end]))]
    (when found
      (let [[full end] (loop [title found, end end, n 0]
                         (if-let [more (when (< n 4) (more-title s end title label))]
                           (recur (str title more) (+ end (count more)) (inc n))
                           [title end]))
            from (or begin start)
            [cut text-start] (title-cut s from end item-id label)
            same? (and (not cut) (= full title))
            full (if cut
                   (str/replace (subs s from cut) #"^[\s\-–—]+|\.{2,}\s*$|[\s\-–—(]+$" "")
                   ;; not full: "EQUITY,<br>RELATED" has no space there
                   (subs s from end))]
        (cond-> {:title (str/trim (str/replace full #"\s+" " "))}
          (or wrapper? (not same?)) (assoc :end (or text-start end)))))))

(defn- finish-heading
  "[title body] of the item whose heading is at node-index: the title,
   completed if need be, and the pieces of text after it, up to end. The
   title is read from all-pieces, since pieces may lack the tables."
  [pieces all-pieces {:keys [item-id original-id title node-index body-start]} end items-map]
  (let [head (->> (range node-index end)
                  (filter #(nth all-pieces %))
                  (take 20)
                  (reductions (fn [{:keys [stop]} i]
                                (let [[break text] (nth all-pieces i)
                                      start (+ stop (count (text/separators break)))]
                                  {:index i :break break :text text :start start :stop (+ start (count text))}))
                              {:stop 0})
                  rest
                  vec)
        s (apply str (mapcat (fn [{:keys [break text]}] [(text/separators break) text]) head))
        done (complete-title s (text/decode-c1 title) item-id (or original-id item-id) items-map (= body-start (inc node-index)))]
    (if-not (:end done)
      [(:title done title) (subvec pieces (min body-start end) end)]
      (let [{:keys [index break text start]} (first (filter #(< (:end done) (:stop %)) head))]
        [(:title done)
         (cond
           (nil? index) (subvec pieces (min end (inc (:index (peek head)))) end)
           (or (<= (:end done) start) (nil? (nth pieces index))) (subvec pieces index end)
           :else (assoc (subvec pieces index end) 0 [break (subs text (- (:end done) start))]))]))))

(def ^:private part-heading-at-end
  (re-pattern (str "(?im)^[ \\t]*(?:<PAGE>[ \\t\\d]*)?part[ \\t]+(?:I{1,3}|IV)\\b"
                   "[\\s.:;*\\-–—_=]*(?:(?:other|financial)\\s+information\\b\\.?)?"
                   "(?:<PAGE>|[\\s\\d.*\\-–—_=])*\\z")))

(defn- trim-part-heading
  "Leaves out the heading of the next part (\"PART II\", \"PART II - OTHER
   INFORMATION\") at the end of the last item of a part."
  [text]
  (let [from (max 0 (- (count text) 400))
        m (re-matcher part-heading-at-end (subs text from))]
    (if (.find m)
      (let [before (subs text 0 (+ from (.start m)))
            line (peek (str/split-lines (subs before (max 0 (- (count before) 200)))))]
        ;; not the end of a sentence in lines: "is incorporated by reference in\nPart III."
        (if (and line (< 45 (count line)) (re-find #"[\p{L}\d,]\s*$" line))
          text
          (str/trimr before)))
      text)))

;;; Cross-reference indexes
;;;
;;; Some filings, mostly of banks and of a few large companies, have no item
;;; headings: an index says on which pages each item is found, under headings
;;; of the filing's own. Such an entry is replaced by the text of its pages.

(defn- index-entries
  "The boundaries whose text is only a reference to pages, as {:item-id
   :title :entry :ranges :captions}, see edgar.pages/references. An entry of
   an index ends where the next one begins, or with its table (:entry-end)."
  [flat-nodes pieces boundaries items-map]
  (let [size (fn [start end]
               (reduce (fn [n i] (if (< n 5000) (+ n (count (second (nth pieces i)))) (reduced n)))
                       0 (range start end)))]
    (keep (fn [[{:keys [item-id original-id body-start] :as boundary} nxt]]
            (let [end (min (:node-index nxt (count flat-nodes))
                           (:entry-end boundary (count flat-nodes)))]
              (when (and (items-map item-id) (< body-start end) (< (size body-start end) 5000))
                (let [[title body] (finish-heading pieces pieces boundary end items-map)]
                  (some-> (pages/references (text/join-pieces body) (nil? nxt))
                          (assoc :item-id item-id :original-id original-id :title title))))))
          (partition-all 2 1 boundaries))))

(defn- mda?
  "True for the id of Management's Discussion and Analysis: 7 in a 10-K, 6 in a
   10-KSB, I-2 in a 10-Q."
  [items-map item-id]
  (boolean (some-> (items-map item-id) (str/starts-with? "Management's Discussion"))))

(defn- signs
  "Phrases that show that a page belongs to an item: the first two words of
   its label, or what financial statements begin with."
  [label]
  (if (re-find #"^Financial Statements" label)
    ["Consolidated Statement" "Consolidated Balance Sheet" "Balance Sheets" "Report of Independent" "Financial Statements"]
    [(re-find #"^\S+(?: \S+)?" label)]))

(defn- unnamed-index-entries
  "Like index-entries, for a filing whose index does not write \"Item\" either
   (see edgar.pages/unnamed-entries). The titles must be those of the items."
  [lines items-map]
  (let [parts? (contains? items-map "I-1")]
    (keep (fn [{:keys [part number title] :as entry}]
            (let [item-id (cond-> number parts? (with-part part))
                  labels [(items-map item-id) (earlier-labels item-id)]]
              (when (and (items-map item-id) (titled-as? {:title title} labels))
                (assoc entry :item-id item-id))))
          (pages/unnamed-entries lines))))

(defn- page-map
  "The printed pages of an HTML document, see edgar.pages/page-map."
  [flat-nodes lines]
  (pages/page-map lines
                  (pages/break-positions flat-nodes #(+ % (subtree-node-count (nth flat-nodes %))))
                  (count flat-nodes)))

(defn- index-sections
  "Item id -> {:title :entry :pages :spans} for the items that a cross-reference
   index of the filing refers to by page, spans being [start end] positions in
   pieces. A section begins at its heading when that is on its first page, and
   ends where the heading of another item is on its last page. {} when the
   pages are not those of this document: a quarter of the entries, and at
   least two, must have the name of the item on the first page they give. An
   item with a single page only counts when the index gives a range for the
   MD&A; else the numbers are first pages, and the last ones are not known."
  [flat-nodes pieces boundaries items-map]
  (let [range? (fn [{:keys [ranges]}] (some #(not= (first %) (second %)) ranges))
        entries (if (seq boundaries)
                  (index-entries flat-nodes pieces boundaries items-map)
                  (unnamed-index-entries (pages/lines pieces) items-map))
        entries (if (some #(and (mda? items-map (:item-id %)) (range? %)) entries)
                  entries
                  (filter range? entries))]
    (if (empty? entries)
      {}
      (let [lines (pages/lines pieces)
            page (page-map flat-nodes lines)
            entries (->> entries
                         (map #(update % :ranges pages/merge-ranges))
                         (filter (fn [{:keys [ranges]}] (and (seq ranges) (every? page (apply concat ranges)))))
                         (mapv (fn [{:keys [item-id title ranges captions] :as entry}]
                                 (let [label (items-map item-id)
                                       heading (pages/heading-position lines (page (ffirst ranges))
                                                                       (into captions [title label]))]
                                   (assoc entry
                                          :heading heading
                                          :sign? (or heading
                                                     (pages/names? lines (page (ffirst ranges)) (signs label))))))))
            headings (keep :heading entries)
            span (fn [{:keys [heading]} i [from to]]
                   (let [own (when (zero? i) heading)
                         start (or own (:start (page from)))
                         {last-start :start last-end :end} (page to)
                         ;; on a single page, only when the own heading is there
                         cut (when (or own (not= from to))
                               (first (sort (filter #(and (< start %) (<= last-start %) (< % last-end)) headings))))]
                     [start (or cut last-end)]))]
        (if (< (count (filter :sign? entries)) (max 2 (/ (count entries) 4)))
          {}
          (into {}
                (map (fn [{:keys [item-id original-id title ranges] :as entry}]
                       [item-id {:title title
                                 :original-id original-id
                                 :entry (:entry entry)
                                 :pages (pages/format-ranges ranges)
                                 :spans (vec (map-indexed #(span entry %1 %2) ranges))}]))
                entries))))))

;;; Links of the table of contents
;;;
;;; A filing in an order of its own (Honeywell, Morgan Stanley) has no item
;;; headings in its body: the table of contents, or an index, names the
;;; sections, by the titles of the items or with their numbers beside them, and
;;; each entry is a link to its section. Where the headings and the pages of an
;;; index give nothing for an item, such a link says where it begins.

(def ^:private contents-stop
  "Entries of a table of contents that are no items, and after the last item."
  #"(?i)signatures?|(?:exhibit|exhibits) index|index (?:to|of) exhibits|.*cross[- ]reference.*")

(def ^:private numbered-entry
  #"(?i)items?\s+(\d{1,2})\s*\(?([A-C])?\)?(?:[.:\s\-–—]+(.*))?")

(defn- entry-item
  "[item-id title] of the item that the text of a link names: the title of an
   item alone (\"Risk Factors\"; Item 1 only as \"Business\"), or its number with
   or without the title (\"Item 1A. Risk Factors\"). nil for other texts."
  [text items-map]
  (when (< 3 (count text) 170)
    (if-let [[_ number letter title] (re-matches numbered-entry text)]
      (let [id (str number (some-> letter str/upper-case))]
        (when (items-map id)
          [id (if (str/blank? title) (items-map id) (clean-title title))]))
      (when-not (re-matches contents-stop text)
        (when-let [id (titled-item text)]
          (when (and (items-map id)
                     (not (re-find #"\d\s*$" text))
                     (or (not= "1" id) (re-matches business-title text)))
            [id text]))))))

(defn- contents-links
  "The links that point forward to a place of the document itself, as {:text
   :target :item-id :title}: :target is the position of the element with the
   id (or the anchor with the name) of the link, :item-id and :title are those
   of entry-item, or missing."
  [flat-nodes items-map]
  (let [anchors (persistent!
                 (reduce-kv (fn [m i node]
                              (let [{:keys [id name]} (when (map? node) (:attrs node))]
                                (cond-> m
                                  (and id (not (get m id))) (assoc! id i)
                                  (and name (= :a (:tag node)) (not (get m name))) (assoc! name i))))
                            (transient {}) flat-nodes))]
    (vec (keep-indexed
          (fn [i node]
            (when (and (map? node) (= :a (:tag node)))
              (when-let [[_ id] (re-matches #"#(.+)" (str (get-in node [:attrs :href])))]
                (when-let [target (get anchors id)]
                  (when (< i target)
                    (let [text (str/trim (str/replace (leading-text node 200) #"\s+" " "))
                          [item-id title] (entry-item text items-map)]
                      (cond-> {:text text :target target}
                        item-id (assoc :item-id item-id :title title))))))))
          flat-nodes))))

(defn- link-sections
  "Item id -> {:title :span} for the items of a 10-K that links of the table
   of contents lead to, the span being [start end] positions in pieces. An item
   begins where its first link points to, and ends where another item or a
   closing entry of the contents (contents-stop) begins, or at ends, the
   positions of the headings found in the body. {} unless the links name three
   items: a single one may be a reference in the text."
  [flat-nodes items-map ends]
  (let [links (contents-links flat-nodes items-map)
        ;; the first link of an item, one with its title before one with the
        ;; number alone: of the two links of a row, "ITEM 1B." has been seen
        ;; to lead elsewhere
        numbered? #(re-matches #"(?i)items?\s+\d{1,2}\s*\(?[A-C]?\)?[.:\s]*" (:text %))
        entries (reduce (fn [m {:keys [item-id] :as link}]
                          (cond-> m (and item-id (not (m item-id))) (assoc item-id link)))
                        {} (concat (remove numbered? links) (filter numbered? links)))
        stops (keep (fn [{:keys [text target item-id]}]
                      (when (or item-id (re-matches contents-stop text)) [target item-id]))
                    links)]
    (if (< (count entries) 3)
      {}
      (into {}
            (map (fn [[item-id {:keys [title target]}]]
                   (let [end (reduce min (count flat-nodes)
                                     (concat (keep (fn [[t id]] (when (and (< target t) (not= id item-id)) t)) stops)
                                             (filter #(< target %) ends)))]
                     [item-id {:title title :span [target end]}])))
            entries))))

(defn- title-end-at-start
  "The position in the text of a section after the title it begins with, the
   link back to the table of contents and the heading of the part above it
   included, or nil when it begins with other words."
  [text title]
  (let [words (remove str/blank? (str/split (str/trim title) #"\s+"))
        m (re-matcher (re-pattern (str "(?i)^\\s*(?:(?:table\\s+of\\s+contents|index|part\\s+[IV]+)\\s+)*" (str/join "\\s+" (map #(java.util.regex.Pattern/quote %) words))
                                       "[\\s.:]*"))
                      text)]
    (when (and (seq words) (.find m))
      (.end m))))

(defn- without-title
  "The text of a section without the title it begins with, and without what
   many filings have above it: the link back to the table of contents and the
   heading of the part."
  [text title]
  (if-let [end (title-end-at-start text title)]
    (subs text end)
    (str/replace text #"(?i)^\s*(?:(?:table\s+of\s+contents|index|part\s+[IV]+)\s*(?:\n|$))+" "")))

(defn- quicklinks-start
  "The position of the list of links that some filing software sets at the end
   of a document under \"QuickLinks\": it repeats the headings, items included.
   The end of the document when there is none."
  [pieces]
  (let [end (count pieces)
        links? #(some->> (nth pieces %) second (re-matches #"(?i)\s*QuickLinks\s*"))]
    (or (when-let [i (some #(when (links? %) %) (range (dec end) -1 -1))]
          (let [after (keep second (subvec pieces (inc i)))]
            ;; the link at the start of the document has "-- Click here" after it
            (when (and (not (re-find #"(?i)^\W*click here" (str (first after))))
                       (< (reduce + (map count after)) 20000))
              i)))
        end)))

(defn- extract-items-html
  "Main HTML extraction path. Returns a map of item-id ->
   {:title \"...\" :text \"...\" :method :html-heading-boundaries}.
   Uses ALL boundaries for end-position calculation so that requesting only
   a subset of items does not cause a requested item's text to bleed into
   the next requested item (skipping unrequested boundaries in between).
   A PART heading after the last item of a part is left out.
   An item that only a list of items names, such as a table of contents, is
   its entry there and no more, and left out when nothing stands behind the
   title; Part I, Item 1 of a 10-Q is then the text between that list and the
   MD&A. Items that only a cross-reference index names have the text of the pages it
   gives, with :method :cross-reference-index, :pages and the :index-entry
   itself (see index-sections). A 10-K item that is still missing, or has under
   500 characters under a heading that is not at the place its link of the
   table of contents points to, is the section of that link, with :method
   :contents-links (see link-sections). Not for a number that the filing uses
   for another item; and in place of an item that has a text under a heading
   outside a list of items, the section must begin with the title of the link.
   opts are passed to find-item-boundaries (:parts? for 10-Q); with
   :remove-tables? true, text in tables is left out (see blank-tables), and so
   are items that only a table of contents names. The texts are without the
   page headers of the filing and its links to the contents (see
   edgar.text/running-headers); the page numbers stay."
  ([tree target-ids] (extract-items-html tree target-ids {}))
  ([tree target-ids opts]
   (let [all-nodes (flatten-nodes tree)
         node-pieces (text/pieces tree)
         text-end (quicklinks-start node-pieces)
         headers (text/running-headers node-pieces)
         ;; blank, so that the positions stay the same
         without-links (fn [v blank] (into (subvec v 0 text-end) (repeat (- (count v) text-end) blank)))
         flat (without-links all-nodes "")
         all-pieces (without-links node-pieces nil)
         found (find-item-boundaries flat (assoc opts :pieces all-pieces))
         remove-tables? (:remove-tables? opts)
         all-boundaries (vec (if remove-tables? (remove (comp zero? :rank) found) found))
         pieces (cond-> all-pieces
                  remove-tables? (blank-tables flat all-boundaries))
         all-count (count all-boundaries)
         items-map (or (:items-map opts) {})
         indexed (index-sections flat all-pieces found items-map)
         items (into (into {}
                           (for [[item-id {:keys [title original-id entry pages spans]}] indexed
                                 :when (target-ids item-id)]
                             [item-id (cond-> {:title title
                                               :text (str/join "\n\n" (map (fn [[start end]] (text/join-pieces (subvec pieces start end) headers)) spans))
                                               :method :cross-reference-index
                                               :pages pages
                                               :index-entry entry}
                                        original-id (assoc :original-id original-id))]))
                     (keep-indexed
                      (fn [i {:keys [item-id original-id entry-end] :as boundary}]
                        (when (and (target-ids item-id) (not (indexed item-id)))
                          (let [next-idx (when (< (inc i) all-count)
                                           (:node-index (nth all-boundaries (inc i))))
                                ;; an entry of a list of items is no more than that entry
                                end-idx (min (long (or next-idx (count flat)))
                                             (long (or entry-end (count flat))))
                                [title body] (finish-heading pieces all-pieces boundary end-idx items-map)
                                ;; the financial statements of a 10-Q without a heading stand
                                ;; between the contents and the MD&A
                                after-contents (when (and entry-end next-idx (= "I-1" item-id)
                                                          (= "I-2" (:item-id (nth all-boundaries (inc i)))))
                                                 (let [table (:table boundary)
                                                       table-end (+ (long table) (long (subtree-node-count (nth flat table))))]
                                                   (when (< table-end (long next-idx))
                                                     (subvec pieces table-end next-idx))))
                                text (cond-> (text/join-pieces (or after-contents body) headers) next-idx trim-part-heading)]
                            ;; an entry with nothing behind its title is no item
                            (when-not (and entry-end (str/blank? text))
                              [item-id (merge {:title title :text text :method :html-heading-boundaries}
                                              (when original-id {:original-id original-id})
                                              (when (str/blank? title)
                                                (later-title text item-id (or original-id item-id) items-map)))]))))
                      all-boundaries))
         ;; the items that are missing, or have next to no text
         ;; the numbers of the filing that stand for other items (see renumber)
         moved (into #{} (keep :original-id) found)
         listed (into #{} (comp (filter :entry-end) (map :item-id)) found)
         short? (fn [item-id]
                  (and (target-ids item-id)
                       (not (indexed item-id))
                       (not (moved item-id))
                       (< (count (:text (items item-id))) 500)))
         linked (when (and (mda? items-map "7") (some short? (keys items-map)))
                  (link-sections flat items-map
                                 (keep #(when (pos? (long (:rank %))) (:node-index %)) found)))
         heading (into {} (map (juxt :item-id :node-index)) found)]
     (into items
           (for [[item-id {:keys [title span]}] linked
                 :when (short? item-id)
                 :let [[start end] span
                       end (min (long end) (long text-end))
                       at (heading item-id)]
                 ;; not when the heading found is that of this very section,
                 ;; around the place the link points to (the anchor may be
                 ;; inside the heading): then the item is as short as it reads
                 :when (and (< (long start) end)
                            (not (and at (<= (- (long start) 100) (long at) end))))
                 :let [section (text/join-pieces (subvec pieces start end) headers)]
                 :when (not (re-find #"(?i)^\s*(?:table\s+of\s+contents\s+)?(?:part\s+[IV]+\W+)?i\s*tems?\b" section))
                 :let [text (without-title section title)]
                 ;; in place of an item that has a text under a heading, not
                 ;; an entry of a list, the section must begin with the title:
                 ;; the links of some filings lead elsewhere
                 :when (and (not (str/blank? text))
                            (or (str/blank? (:text (items item-id)))
                                (listed item-id)
                                (title-end-at-start section title)))]
             [item-id {:title title :text text :method :contents-links}])))))

;;; ---------------------------------------------------------------------------
;;; Plain-text item boundary detection (pre-2000 filings)
;;; ---------------------------------------------------------------------------

(def ^:private text-item-pattern
  "Plain-text item heading: a whole line \"ITEM <id>[.:-] <title>\", or
   \"ITEMS 1 AND 2. <title>\", after a PART heading perhaps (\"PART I  ITEM 1.
   BUSINESS\"). The id is matched atomically and the title must
   not start with a lower-case letter, so wrapped prose lines such as
   \"Item 7 of this Form 10-K under the heading ...\" are not headings."
  (let [id (item-id-regex "[IVX]+[ \\t]*-[ \\t]*")
        more (more-ids-regex "[ \\t]")]
    (re-pattern (str "(?im)^[ \\t]*(?:PART[ \\t]+(?:I{1,3}|IV)\\b[ \\t.,:;\\-–—]*)?"
                     (format item-word "[ \\t]") "|S[ \\t]+(?=" id more "))"
                     "((?>" id "|" (letter-one-regex "[ \\t]") "))(?:" more ")?+"
                     "[ \\t]*+[.:\\-–—]?+[ \\t]*+(?!(?-i:[a-z]))([^\\r\\n]{0,200})$"))))

(def ^:private text-part-pattern
  "Plain-text PART heading at the start of a line, not \"Part II of this
   report\"."
  #"(?im)^[ \t]*PART[ \t]+(I{1,3}|IV)\b(?![ \t]+(?-i:[a-z]))")

(def ^:private open-line-end
  "The end of a line in the middle of a sentence: a word that ends none, a
   comma, a semicolon, an opening bracket or quotation mark, \"in Part II\",
   the mark of the next part of an enumeration (\"Item 1. Business, (b)\")."
  (re-pattern (str "(?i)(?:[,;(\\[]"
                   "|(?:[,;]|\\b(?:and|or|in|to|of|under))\\s+\\((?:[a-z]|[ivx]+|\\d{1,2})\\)"
                   "|\\b(?:and|or|see|in|to|of|the|under|with|within|into|also|by|from|for|at|this|per)"
                   "|\\b(?:and|or|see|in|to|of|under|with|by|from)\\s+part\\s+[IVX]+\\s*[-–—]*"
                   "|(?<![\\w.!?)\"“”'’`])[\"“'‘`]+)$")))

(defn- line-above
  "The line right above the one that begins at pos, without tags; \"\" at the
   start of the text."
  [^String text ^long pos]
  (if (pos? pos)
    (let [end (dec pos)]
      (-> (subs text (inc (.lastIndexOf text "\n" (dec end))) end)
          (str/replace #"<[^>]*>" " ")
          str/trim))
    ""))

(def ^:private bare-line
  "A line that may stand right above a heading: a PART heading, or the \"and\"
   between two headings."
  #"(?i)\W*(?:part\s+[IVX]+\W*|and|or|&)")

(defn- sentence-goes-on?
  "True when the line right above the one that begins at pos stops in the
   middle of a sentence, so that \"Item 6\" or \"Part II\" at pos is a mention:
   \"see\\nItem 6 (Selected Financial Data)\". A blank line, a PART heading and
   the \"and\" between two headings may stand above a heading."
  [text pos]
  (let [line (line-above text pos)]
    (and (not (re-matches bare-line line))
         (boolean (re-find open-line-end line)))))

(defn- runs-on?
  "True for a line that begins with an item and goes on as a sentence in the
   line right below: \"Item 6--Selected Financial Data and Notes 18 and 19 to
   our Consolidated\" / \"Financial Statements further discuss these ...\"."
  [^String text {:keys [title end]}]
  (let [below (second (str/split-lines (subs text end (min (count text) (+ (long end) 400)))))
        lower #(count (re-seq #"(?<=\s)\p{Ll}+" %))]
    (boolean (and below
                  (not (re-find #"\p{Ll}{2}[.:]\s|[.:]\s*$" title))
                  (re-find #"\s(?:to|in|of|on|by|with)\s+(?:our|its|their|this|these)\s" title)
                  (< 45 (count below))
                  (< 3 (lower below))))))

(defn- after-prose?
  "True for a line that looks like a mention of an item although the line above
   it may end a sentence: that line is prose, and most words behind the number
   are not those of the title (\"Item 1. Business, Recent Developments\")."
  [text {:keys [item-id title start]} items-map]
  (let [line (line-above text start)
        known (set (mapcat label-words [(items-map item-id) (earlier-labels item-id)]))
        words (label-words title)]
    (and (< 45 (count line))
         (boolean (re-find #"\p{Ll}" line))
         (< (* 2 (count (filter known words))) (count words)))))

(defn- heading-matches
  "All item headings of a plain text as {:id :title :start :end}, without
   mentions within a sentence (see sentence-goes-on?). A heading right below
   another one stays, even if the title above is cut off (\"Item 7. ...
   Financial Condition and\")."
  [^String text items-map]
  (let [^java.util.regex.Matcher m (re-matcher text-item-pattern text)]
    (loop [acc [], heading-end nil]
      (if (.find m)
        (let [start (.start m)
              below-heading? (and heading-end (<= (- start (long heading-end)) 2))]
          (if (and (not below-heading?) (sentence-goes-on? text start))
            (recur acc nil)
            (let [[id title] (heading-id+title m items-map)]
              (recur (conj acc {:id id :title title :start start :end (.end m)}) (.end m)))))
        acc))))

(defn- part-starts
  "[start part] of each PART heading of a plain text, in order, without
   mentions within a sentence."
  [^String text]
  (let [^java.util.regex.Matcher m (re-matcher text-part-pattern text)]
    (loop [acc []]
      (if (.find m)
        (recur (cond-> acc
                 (not (sentence-goes-on? text (.start m)))
                 (conj [(.start m) (str/upper-case (.group m 1))])))
        acc))))

(def ^:private mda-title-line
  "A line that is the title of Management's Discussion and Analysis, or its
   first line, and nothing else: no \"Item\", at most a bare number before it
   (\"2.   Management's Discussion and Analysis of Financial Condition and\"),
   and no page number behind it, as an entry of the contents has."
  #"(?im)^[ \t]*(?:\d\.[ \t]+)?(MANAGEMENT['’`]?S[ \t]+DISCUSSION[ \t]+AND[ \t]+ANALYSIS(?:[ \t]+OF(?:[ \t]+[A-Za-z][A-Za-z ,]*)?)?)[ \t]*$")

(defn- title-mda
  "The headings of a plain-text 10-Q, with one more for a Management's
   Discussion and Analysis whose heading in the body is the title alone,
   \"MANAGEMENT'S DISCUSSION AND ANALYSIS OF\" / \"FINANCIAL CONDITION ...\",
   while \"Item 2.\" stands only in the table of contents. Only when no
   heading of item I-2 has 1,000 characters up to the next heading (an entry
   of the contents may run over some lines). The heading is the first
   such line after the last I-2 heading that is no entry of a table of
   contents (no line with a page number at its end, an item or a part in the
   600 characters below) and has 1,500 characters before the next heading.
   A line in lower case is the first line of the text, and the title is blank.
   Returns the heading, or nil."
  [^String text headings]
  (let [sized (map (fn [[h nxt]] (assoc h :size (- (long (if nxt (:start nxt) (count text))) (long (:end h)))))
                   (partition-all 2 1 headings))
        own (filter #(= "I-2" (:item-id %)) sized)
        from (long (if (seq own) (:end (last own)) 0))
        next-start (fn [pos] (or (some #(when (< pos (long (:start %))) (:start %)) headings) (count text)))
        entry? (fn [end]
                 (boolean (re-find #"(?im)[ \t.]{2,}\d{1,3}[ \t]*$|^[ \t]*(?:ITEM[ \t]+\d|PART[ \t]+I)"
                                   (subs text end (min (count text) (+ (long end) 600))))))
        ^java.util.regex.Matcher m (re-matcher mda-title-line text)
        found (when (not-any? #(<= 1000 (long (:size %))) own)
                (loop []
                  (when (.find m)
                    (let [start (.start m) end (.end m)]
                      (if (and (<= from start)
                               (not (sentence-goes-on? text start))
                               (not (entry? end))
                               (<= 1500 (- (long (next-start end)) end)))
                        (let [title (str/replace (.group m 1) #"\s+" " ")]
                          (if (or (title-case? title) (not (re-find #"\p{Ll}" title)))
                            ;; the second line of the title is no text, also
                            ;; after a blank line
                            (let [[more line] (re-find #"^\r?\n(?:[ \t]*\r?\n)?([^\n]*)" (subs text end))
                                  line (some-> line str/trim)]
                              (if (and line (continues-title? title line))
                                {:item-id "I-2" :title (str title " " (str/replace line #"\s+" " "))
                                 :start start :end (+ end (count more))}
                                {:item-id "I-2" :title title :start start :end end}))
                            ;; a sentence that begins with these words is text
                            {:item-id "I-2" :title "" :start start :end start}))
                        (recur))))))]
    (some-> found (assoc :below (subs text (:start found) (min (count text) (+ (long (:start found)) 250)))))))

(defn- with-title-mda
  "headings (tidied) with the heading that title-mda finds, if any. The
   headings are tidied again from all of them (tidy, a function of the
   headings before tidying), since the new one may stand between two headings
   of an item that counted as one (the entry of the contents and the heading
   in the body). The section ends at the next heading, or at a PART II heading
   before it, which becomes a boundary without an item."
  [^String text headings all tidy parts]
  (if-let [found (title-mda text headings)]
    (let [at? (fn [hs] (some #(= (:start found) (:start %)) hs))
          again (tidy (sort-by :start (conj (vec all) found)))
          headings (if (at? again) again (sort-by :start (conj (vec headings) found)))
          stop (or (some #(when (< (long (:end found)) (long (:start %))) (:start %)) headings) (count text))
          part (some (fn [[pos part]] (when (and (= "II" part) (< (long (:end found)) (long pos) (long stop))) pos))
                     parts)]
      (if part
        (sort-by :start (conj (vec headings) {:item-id nil :title "" :start part :end part}))
        headings))
    headings))

(defn- index-column
  "The document in whose column the pages stand that are all of an item, from
   start to end in text, when the heads of the columns (\"Form 10-K\", \"Annual
   Report\", \"Proxy Statement\") are above the first item: :annual-report,
   :proxy or nil."
  [^String text first-item start end]
  (let [body (when (< (- (long end) (long start)) 300) (subs text start end))
        middle (fn [^java.util.regex.Matcher m] (/ (+ (.start m) (.end m)) 2))
        found (fn [re s] (let [m (re-matcher re s)]
                           (loop [out []] (if (.find m) (recur (conj out (middle m))) out))))]
    (when (and body (re-find #"\d" body) (not (re-find #"\p{L}" body)))
      (let [head (->> (str/split-lines (subs text (max 0 (- (long first-item) 3000)) first-item))
                      (filter #(and (re-find #"\bAnnual\b" %) (re-find #"\b(?:Proxy|Form|10-K)\b" %)
                                    (re-find #"\S\s{3,}\S" %)))
                      last)
            columns (for [[re target] {#"\bAnnual\b" :annual-report, #"\bProxy\b" :proxy, #"\b(?:Form|10-K)\b" nil}
                          at (some->> head (found re))]
                      [at target])
            line-start (inc (.lastIndexOf text "\n" (dec (long start))))
            pages (mapcat #(found #"\d{1,3}(?:\s*[-–—]{1,2}\s*\d{1,3})?" %)
                          (str/split-lines (str (str/replace (subs text line-start start) #"\S" " ") body)))
            targets (when (seq columns)
                      (distinct (map (fn [at] (second (apply min-key #(abs (- (first %) at)) columns))) pages)))]
        (when (= 1 (count targets))
          (first targets))))))

(def ^:private part-line
  "A line of a plain text that is a PART heading and nothing else. Group 1 is
   the part."
  #"(?im)^[ \t]*PART[ \t]+(I{1,3}|IV)\b[ \t.:\-–—_=*]*$")

(def ^:private business-line
  "A line of a plain text that is the title of Item 1 and nothing else, in
   capitals. Group 1 is the title."
  #"(?m)^[ \t]*((?:DESCRIPTION[ \t]+OF[ \t]+)?(?:THE[ \t]+)?BUSINESS)\.?[ \t]*$")

(defn- text-part-one
  "The heading of Item 1 in a plain-text 10-K that has none for it, or only
   an entry in its table of contents (no heading of the item has 300
   characters up to the next one): the first PART I line, or line that is
   \"BUSINESS\" alone, with 1,500 characters up to the next heading, which
   must be that of Item 1A, 1B or 2, and no other PART line between them (as
   in a table of contents). The title is \"BUSINESS\" when the filing says so
   there, in any case and after a \"1.\" perhaps on the line below PART I,
   else blank. headings are those found, in order. Returns the heading
   or nil. See part-one-item for HTML."
  [^String text headings]
  (let [size (fn [[h nxt]] (- (long (if nxt (:start nxt) (count text))) (long (:end h))))
        found (fn [re k]
                (let [m (re-matcher re text)]
                  (loop [out []]
                    (if (.find m)
                      (recur (conj out {:start (.start m) :end (.end m) k (.group m 1)}))
                      out))))]
    (when (not-any? #(and (= "1" (:item-id (first %))) (<= 300 (long (size %))))
                    (partition-all 2 1 headings))
      (let [parts (map #(update % :part str/upper-case) (found part-line :part))
            lines (sort-by :start (concat parts (found business-line :title)))
            begins? (fn [{:keys [start end part]}]
                      (let [nxt (first (filter #(< (long end) (long (:start %))) headings))]
                        (and (or (nil? part) (= "I" part))
                             nxt
                             (#{"1A" "1B" "2"} (:item-id nxt))
                             (<= 1500 (- (long (:start nxt)) (long end)))
                             (not-any? #(and (not= "I" (:part %)) (< (long start) (long (:start %)) (long (:start nxt))))
                                       parts))))]
        (when-let [{:keys [start end title]} (first (filter begins? lines))]
          (let [;; "BUSINESS" or "1. Business" on the next line with text, below PART I
                [below line] (when-not title
                               (re-find #"(?i)^\s*\n[ \t]*(?:1[.:]?[ \t]+)?((?:DESCRIPTION[ \t]+OF[ \t]+)?(?:THE[ \t]+)?BUSINESS)\.?[ \t]*(?=\r?\n)"
                                        (subs text end (min (count text) (+ (long end) 400)))))]
            {:item-id "1"
             :title (str/replace (or title line "") #"\s+" " ")
             :start start
             :end (+ (long end) (count below))}))))))

(defn- listed-headings
  "The headings of a plain text that are entries of a list of items, a table
   of contents or an index of pages, as a set: eight or more that follow each
   other with under 400 characters between them. The last entry of a list is
   not among them, since the text after it is not known to be short."
  [headings]
  (->> (partition-all 2 1 headings)
       (partition-by (fn [[h nxt]] (boolean (and nxt (< (- (long (:start nxt)) (long (:end h))) 400)))))
       (filter (fn [run] (let [[h nxt] (first run)]
                           (and nxt (<= 8 (count run)) (< (- (long (:start nxt)) (long (:end h))) 400)))))
       (into #{} (mapcat #(map first %)))))

(defn- extract-items-text
  "Extract item sections from plain-text filing content using regex boundaries.
   Returns a map of item-id ->
   {:title \"...\" :text \"...\" :method :plain-text-regex} for the ids in
   target-ids.

   Every item heading line delimits a section, whether requested or not, so
   a requested item's text never runs into the next item; page headers that
   repeat a heading do not (see tidy-headings), nor do mentions of an item
   within a sentence (see sentence-goes-on?) and headings out of place (see
   drop-strays). An entry of a list of items (see listed-headings) is no
   section of an item that has a heading elsewhere, also when the list stands
   at the end. In a 10-K or 10-KSB without a heading for Item 1, the item
   begins at the PART I line or at the line \"BUSINESS\" (see text-part-one). With :parts? true
   (10-Q), ids are prefixed with the most recent PART heading (\"I-2\"), or
   with the part that the title of the item shows (see part-by-title);
   :items-map is passed to resolve-letter-suffix. With :remove-tables? true,
   <TABLE> blocks are left out.

   The heading line itself (\"ITEM 7. MD&A\") is excluded from :text — only
   the body content between consecutive headings is returned, consistent with
   the HTML path where heading nodes are not included in :text. The texts are
   without the page headers of the filing (see edgar.text/plain-headers)."
  ([text target-ids] (extract-items-text text target-ids {}))
  ([text target-ids {:keys [parts? items-map remove-tables?]}]
   (let [parts (when parts? (part-starts text))
         headers (text/plain-headers text)
         ;; a PART heading may stand on the line of the item
         part-at (fn [pos] (last (take-while #(<= (first %) pos) parts)))
         ;; the part of the last PART heading, or the one that the title of an
         ;; item has shown since (see part-by-title)
         with-parts (fn [headings]
                      (:out (reduce (fn [{:keys [part heading out]} {:keys [id title start end] :as h}]
                                      (let [[_ named :as at] (part-at start)
                                            part (if (= at heading) part named)
                                            title (if (str/blank? title)
                                                    (str (re-find #"\S[^\n]*" (subs text end (min (count text) (+ (long end) 200)))))
                                                    title)
                                            part (part-by-title part id title (or items-map {}))]
                                        {:part part :heading at :out (conj out (assoc h :part part))}))
                                    {:out []}
                                    headings)))
         matches (for [{:keys [id title start end part]} (cond-> (heading-matches text items-map)
                                                           parts? with-parts)
                       :let [item-id (cond-> (normalize-item-id id)
                                       parts? (with-part part))
                             title (str/replace title #"^[\s\-–—]+|\s+[\-–—]*$" "")]
                       ;; "Item No. 1" of the matters put to a vote, "Part IV, Item 14"
                       ;; in a list of the documents incorporated by reference
                       ;; and "Part II, Item 7, "Management's Discussion ..." discusses"
                       :let [line (subs text start end)]
                       :when (or (not (re-find #"(?i)^\s*(?:item\.?\s+no|part)\b" line))
                                 (and (own-title? item-id title (or items-map {}))
                                      ;; after PART, the title must begin as that of the item:
                                      ;; not "PART I, Item 3. There are no legal proceedings"
                                      (or (re-find numbered-no line)
                                          (and (re-find #"^\p{L}" title)
                                               (some #(= (key-word title) (key-word %))
                                                     (keep identity [(get items-map item-id) (earlier-labels item-id)]))))))]
                   {:item-id item-id
                    :title title
                    :start start
                    :end end})
         matches (renumber (map (fn [{:keys [start] :as h}]
                                  (assoc h :below (subs text start (min (count text) (+ (long start) 250)))))
                                matches)
                           items-map)
         tidy (fn [headings]
                (->> (tidy-headings headings (or items-map {}) (constantly false))
                     (map (fn [h]
                            (assoc h
                                   :mention? (or (after-prose? text h (or items-map {}))
                                                 (runs-on? text h)))))
                     (#(drop-strays % (or items-map {})))))
         all matches
         matches (cond->> (tidy all) parts? (#(with-title-mda text % all tidy parts)))
         part-one (when (and (not parts?) (contains? items-map "1") (contains? items-map "2"))
                    (text-part-one text matches))
         matches (cond->> matches
                   part-one (#(sort-by :start (conj (vec (remove (comp #{"1"} :item-id) %)) part-one))))
         listed (listed-headings matches)
         unlisted (into #{} (comp (remove listed) (map :item-id)) matches)]
     (into {}
           (for [[{:keys [item-id original-id title start end] :as h} next-m] (partition-all 2 1 matches)
                 :when (and (target-ids item-id)
                            ;; an entry of a list at the end does not stand for
                            ;; an item that has a section
                            (not (and (listed h) (unlisted item-id))))]
             (let [body-end (if next-m (:start next-m) (count text))
                   head (subs text start (min body-end (+ end 1500)))
                   done (complete-title head title item-id (or original-id item-id) (or items-map {}) false)
                   title (:title done title)
                   column (index-column text (:start (first matches)) (if-let [e (:end done)] (+ start e) end) body-end)
                   body (cond-> (subs text (if-let [e (:end done)] (+ start e) end) body-end)
                          remove-tables? text/remove-sgml-tables
                          true str/trim
                          next-m trim-part-heading
                          true (text/plain-body headers))]
               [item-id (cond-> {:title title
                                 :text body
                                 :method :plain-text-regex}
                          original-id (assoc :original-id original-id)
                          column (assoc :refers-to column))]))))))

;;; ---------------------------------------------------------------------------
;;; Items in other documents
;;; ---------------------------------------------------------------------------

(defn- mark-references
  "The items with :refers-to where the text is in another document (see
   edgar.references/refers-to), except lists of exhibits. Item 14 was one until
   2003; since then it refers to the proxy statement or to nothing. Item 16,
   the summary, has the end of the filing after it."
  [items items-map]
  (into {}
        (map (fn [[item-id {:keys [title text method] :as item}]]
               (let [target (when-not (or (= :cross-reference-index method)
                                          (re-find #"(?i)\bexhibits?\b" (str title " " (items-map item-id))))
                              (references/refers-to text (mda? items-map item-id)))
                     target (case item-id
                              "14" (#{:proxy} target)
                              "16" nil
                              target)]
                 [item-id (cond-> item target (assoc :refers-to target))])))
        items))

(defn- item-line?
  "True for the line of a heading of an item other than the MD&A."
  [line]
  (boolean (re-find #"(?i)^(?:part\s+[IVX]+\W+)?items?\s*(?!7\b|7A|2\b)\d{1,2}[A-C]?\b\s*[.:\-–—]" (:text line))))

(defn- lines-after
  "The lines after the item with that text, which is found by the longest line
   of it, or nil."
  [lines text]
  (let [squeeze #(str/trim (str/replace % #"\s+" " "))
        words (apply max-key count "" (map squeeze (str/split-lines text)))]
    (when (< 5 (count words))
      (some (fn [i] (when (str/includes? (squeeze (:text (nth lines i))) words)
                      (subvec lines (inc i))))
            (range (dec (count lines)) -1 -1)))))

(defn- mda-text
  "The text of Management's Discussion and Analysis in a document, or nil when
   it is not found: an annual report, or with own? true the filing itself,
   where it is looked for after the item. reference is the text of the item
   that refers to it. Its pages are not those of the filing when it refers to
   the annual report (pages? false)."
  [content reference {:keys [remove-tables? own? pages?] :or {pages? true}}]
  (let [span (fn [lines page]
               (if own?
                 (some-> (lines-after lines reference)
                         (references/mda-span page (if pages? reference "") item-line?))
                 (references/mda-span lines page reference)))
        ;; else the item keeps its reference
        enough #(when (< 200 (count (re-seq #"\S+" %))) %)]
    (if (text/plain-content? content)
      (let [lines (references/text-lines content)
            page (pages/page-map lines (references/text-breaks content) (count content))]
        (when-let [{:keys [start end]} (span lines page)]
          (cond-> (subs content start end)
            remove-tables? text/remove-sgml-tables
            true (text/plain-body (text/plain-headers content))
            true enough)))
      (let [tree (text/parse-html content)
            flat (flatten-nodes tree)
            pieces (text/pieces tree)
            lines (pages/lines pieces)]
        (when-let [{:keys [start end]} (span lines (page-map flat lines))]
          (enough
           (text/join-pieces (subvec (cond-> pieces
                                       remove-tables? (blank-tables flat [{:node-index start}]))
                                     start end)
                             (text/running-headers pieces))))))))

(defn- exhibit-13-mda
  "{:text :exhibit} of the MD&A in the first exhibit 13 that has it, or nil."
  [filing reference opts]
  (some (fn [{:keys [type name]}]
          (when (and (re-find #"^EX-13(?!\d)" type)
                     (not (re-find #"(?i)\.(?:pdf|jpg|gif)$" name)))
            (when-let [mda (some-> (filing/filing-document filing name)
                                   ;; too deeply nested HTML
                                   (as-> content (try (mda-text content reference opts)
                                                      (catch StackOverflowError _ nil))))]
              {:text mda :exhibit type})))
        (filing/filing-exhibits filing)))

(defn- resolve-mda
  "The items with the text of Management's Discussion and Analysis where the
   item only refers to it: from exhibit 13 with :exhibit-13? true, else from
   the end of the filing itself, content, when it is there."
  [filing content items {:keys [items-map exhibit-13?] :as opts}]
  (let [[item-id {:keys [text refers-to method] :as item}]
        (first (filter (fn [[item-id _]] (mda? items-map item-id)) items))
        annual-report? (or (= :annual-report refers-to)
                           (and item (not= :cross-reference-index method) (references/index-pages text)))
        found (or (when (and annual-report? exhibit-13?)
                    (some-> (exhibit-13-mda filing text opts) (assoc :method :exhibit-13)))
                  (when (#{:annual-report :same-document} refers-to)
                    (when-let [mda (mda-text content text (assoc opts :own? true :pages? (= :same-document refers-to)))]
                      {:text mda :method :same-document})))]
    (if found
      (assoc items item-id (-> (dissoc item :refers-to)
                               (merge found)
                               (assoc :reference text)))
      items)))

;;; ---------------------------------------------------------------------------
;;; Main extraction API
;;; ---------------------------------------------------------------------------

(defn- mend-title
  "A title without the space that splits its first word after the first
   letter: \"R isk Factors\". \"A\" and \"I\" are words."
  [title]
  (some-> title (str/replace #"^([B-HJ-Z])\s+(?=\p{Ll}{2})" "$1")))

(defn extract-items
  "Extract item sections from a filing.
   Returns a map of item-id -> {:title \"...\" :text \"...\" :method ...}.

   filing  : filing metadata map (from edgar.filings/get-filings)
   Options:
     :items          - set of item ids to extract e.g. #{\"7\" \"1A\"} (default: all)
     :remove-tables? - leave out the text of <table> elements, except item
                       headings set as a table and rows that hold sentences,
                       since some filings set whole pages as tables (default:
                       false); in plain-text filings, the <TABLE> blocks
     :exhibit-13?    - take the text of Management's Discussion and Analysis
                       from exhibit 13 when the item refers to the annual
                       report (default: false; fetches the exhibit)

   A combined heading such as \"Items 1 and 2. Business and Properties\" is
   returned under its first item (\"1\"); there is no \"2\" then.

   Form types without an item list of their own use their base form's:
   10-K405, 10-KT and 10-KT405 the 10-K items, 10-KSB40 the 10-KSB items,
   10-QT and 10-QSB the 10-Q items; amendments (/A) their base form's.

   Some filings have no item headings, only an index of the pages of each
   item. Such an item has the text of those pages, with :method
   :cross-reference-index, :pages (\"18-29, 34-36\") and :index-entry, the words
   of the index. Its sections begin and end with a page where no heading of an
   item is found. When the pages are those of another document, such as the
   annual report in an exhibit, :text is the entry of the index.

   A 10-K in an order of its own (Honeywell, Morgan Stanley) has its sections
   under titles and in places that the form does not know, and names them in a
   table of contents or an index whose entries are links. An item for which
   the headings and the pages give nothing, or only its entry in such a list,
   is the section that a link with the title of the item (\"Risk Factors\") or
   its number leads to, up to where the next item begins, with :method
   :contents-links. A section of the filing's own that follows it, and that no
   entry names as an item, is part of it.

   An item whose text is elsewhere, for the most part at least, has
   :refers-to, which is :annual-report (\"incorporated by reference to pages 18
   through 22 of the 1997 Annual Report\"), :proxy (most items 10 to 13),
   :exhibit or, for another place of the filing itself (\"See page F-1\"),
   :same-document; :text is the reference then. The list of exhibits is not
   marked. When Management's Discussion and Analysis is found at the end of the
   filing, such as in an appendix, the item has that text, :method
   :same-document and :reference, but no :refers-to.

   With :exhibit-13? true, Management's Discussion and Analysis is taken from
   the annual report in exhibit 13 when the item refers to it: the item has
   :method :exhibit-13, :exhibit, the type of the exhibit (\"EX-13.1\"), and
   :reference, what the filing itself says, but no :refers-to. The section
   begins with its heading, and ends with the pages that the reference names
   or where the financial statements begin. When it is not found, the item
   stays as it is, with :refers-to.

   A few 10-Ks have item numbers of their own, such as those of Form 10-KSB,
   where Management's Discussion and Analysis is Item 6. When the titles show
   that, the items have their usual ids (\"7\"), and :original-id is the number in
   the filing (\"6\").

   A 10-K without a heading for Item 1, which goes from \"PART I\" straight to
   the text, has the item from there to Item 1A; its :title is blank unless the
   filing writes \"Business\" there.

   An item that only a list of items names, such as a table of contents, is
   its entry there and no more (a page number, \"N/A\"); with nothing behind
   the title, and with :remove-tables? true, there is no such item.

   A 10-K whose headings are the titles of the items alone (\"BUSINESS\",
   \"RISK FACTORS\"), and a filing that names the item behind the title
   (\"Risk Factors (Item 1A)\"), are read by those headings when there are no
   others.

   10-Q item ids carry their part: \"I-1\" ... \"I-4\", \"II-1\" ... \"II-6\"
   (\"I-2\" is MD&A, \"II-1A\" Risk Factors). The part is that of the last
   PART heading, or the one that the title of the item shows: many 10-Qs have
   \"PART I\" only in their table of contents. A plain-text 10-Q whose
   Management's Discussion and Analysis has the title alone as its heading,
   without \"Item 2\", has it under \"I-2\" from that line on. User-supplied ids are
   normalized, so \"i 2\" and \"ii-1a\" work too.

   Example:
     (extract-items f :items #{\"7\" \"1A\"} :remove-tables? true)
     ;=> {\"7\"  {:title \"Management's Discussion...\" :text \"...20k chars...\"
     ;            :method :html-heading-boundaries}
     ;    \"1A\" {:title \"Risk Factors\" :text \"...\" :method :html-heading-boundaries}}"
  [filing & {:keys [items remove-tables? exhibit-13?]
             :or {remove-tables? false exhibit-13? false}}]
  (let [form (:form filing)
        items-map (items-for-form form)
        opts {:parts? (= "10-Q" (form-family form))
              :items-map items-map
              :remove-tables? remove-tables?}
        target-ids (if items
                     (set (map normalize-item-id items))
                     (set (keys items-map)))
        html (filing/filing-html filing)
        ;; a plain-text filing in <pre> goes the way of plain text
        html (or (some-> html text/preformatted) html)
        found (cond
                (str/blank? html) {}

                (text/html-content? html)
                (extract-items-html (text/parse-html html) target-ids opts)

                :else
                (extract-items-text html target-ids opts))
        marked (-> (mark-references found items-map)
                   (update-vals #(update % :title mend-title)))]
    (if (seq marked)
      (resolve-mda filing html marked (assoc opts :exhibit-13? exhibit-13?))
      marked)))

(defn extract-item
  "Extract a single item section from a filing.
   Returns {:title \"...\" :text \"...\" :method ...} or nil. The options are
   those of extract-items, without :items."
  [filing item-id & {:as opts}]
  (get (extract-items filing (assoc opts :items #{item-id})) (normalize-item-id item-id)))

;;; ---------------------------------------------------------------------------
;;; Batch extraction (edgar-crawler analog)
;;; ---------------------------------------------------------------------------

(defn batch-extract!
  "Extract item sections from a seq of filings and write
   {accessionNumber}.edn to output-dir. Returns one map per filing processed
   (skipped filings are left out):
     {:accession-number \"...\" :status :ok :items (\"1\" \"7\" ...)} or
     {:accession-number \"...\" :status :error :message \"...\"}
   Options:
     :items          - set of item ids to extract (default: all)
     :remove-tables? - leave out the text of <table> elements, except item
                       headings set as a table and rows that hold sentences
                       (default: false)
     :exhibit-13?    - take Management's Discussion and Analysis from exhibit
                       13 when the item refers to it (default: false)
     :skip-existing? - skip if output file already exists (default: true)"
  [filing-seq output-dir & {:keys [items remove-tables? exhibit-13? skip-existing?]
                            :or {remove-tables? false exhibit-13? false skip-existing? true}
                            :as opts}]
  (schema/validate! schema/BatchExtractArgs (or opts {}))
  (fs/create-dirs output-dir)
  (doall
   (for [f filing-seq
         :let [acc (:accessionNumber f)
               out-file (fs/path output-dir (str acc ".edn"))]
         :when (or (not skip-existing?) (not (fs/exists? out-file)))]
     (try
       (let [extracted (extract-items f :items items :remove-tables? remove-tables? :exhibit-13? exhibit-13?)]
         (spit (str out-file) (pr-str extracted))
         {:accession-number acc :status :ok :items (keys extracted)})
       (catch Exception e
         {:accession-number acc :status :error :message (.getMessage e)})))))
