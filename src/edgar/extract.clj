(ns edgar.extract
  (:require [edgar.filing :as filing]
            [edgar.tables :as tables]
            [edgar.text :as text]
            [clojure.string :as str]
            [hickory.core :as hickory]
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
   spellings \"1(A)\" and \"1.A.\" of a lettered item. A plain letter suffix
   is only taken when it is not followed by a lower-case letter. part-regex
   matches the part and what separates it from the number (\"II-\")."
  [part-regex]
  (str "(?:" part-regex ")?\\d{1,2}"
       "(?:[A-Z](?!(?-i:[a-z]))|(?<=[1789])(?:\\((?-i:[A-C])\\)|\\.(?-i:[A-C])(?=\\.)))?"
       "(?:\\.\\d{2})?"))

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
   sorts that out. A combined heading (\"Items 1 and 2. Business and
   Properties\") has the id of its first item."
  (let [id (item-id-regex "[IVX]+\\s*[-\\s]\\s*")
        ;; or an \"and\" at the end, when the rest is in the next table cell
        more (str "(?:" (more-ids-regex "\\s") "|\\s*[.,]?\\s*(?:and|&)\\s*$)")]
    (re-pattern (str "(?i)^\\s*item(?:\\s+|s\\s+(?=" id more "))"
                     "(" id ")(?:" more ")?"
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
  "Trim a captured heading title; when the regex capture hit its length cap,
   drop the trailing partial word so titles never end mid-word."
  [s]
  (let [t (str/trim (str s))]
    (if (>= (count t) 160)
      (str/trim (str/replace t #"\s+\S*$" ""))
      t)))

;;; ---------------------------------------------------------------------------
;;; Hickory tree utilities
;;; ---------------------------------------------------------------------------

(defn- node-text
  "Recursively extract all text strings from a hickory node.
   Normalizes non-breaking spaces (\\u00A0) to regular spaces."
  [node]
  (cond
    (string? node) (str/replace node "\u00A0" " ")
    (map? node) (str/join "" (map node-text (:content node)))
    :else ""))

(defn- leading-text
  "The start of node-text: at least the first n non-blank characters, or all
   of it when there are fewer. Every kind of space is an ordinary one: some
   filing software writes \"Item&#8201;5.02\" with a thin space. Elements nest, so building the whole text of
   each one would take time that grows with size times depth."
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
                (map? node) (reduce walk seen (:content node))
                :else seen))]
      (walk 0 node))
    (str sb)))

(defn- flatten-nodes
  "Return a flat indexed vector of all hickory nodes in document order."
  [tree]
  (let [result (transient [])]
    (letfn [(walk [node]
              (conj! result node)
              (when (map? node)
                (doseq [child (:content node)]
                  (walk child))))]
      (walk tree))
    (persistent! result)))

;;; ---------------------------------------------------------------------------
;;; HTML heading boundary detection
;;;
;;; Strategy:
;;; 1. Flatten the full hickory tree into a document-order node sequence
;;; 2. Walk each node; when its text matches item-pattern, record the
;;;    node index as a boundary
;;; 3. Leave out headings that begin no section: page headers that repeat
;;;    one, and "Item 1. Financial Statements" inside a 10-K (tidy-headings)
;;; 4. Deduplicate: keep only the *last* match per item-id (avoids
;;;    table-of-contents entries which come before the real heading), and
;;;    prefer matches outside tables that list several items
;;; 5. Slice the text pieces of the nodes (edgar.text/pieces, same positions)
;;;    between consecutive boundary indices and join each slice
;;;
;;; Many filings set a heading as a small layout table, "Item 1." in one
;;; cell and "Business" in the next. Headings are therefore always looked for
;;; in the whole document; :remove-tables? only drops text afterwards.
;;; ---------------------------------------------------------------------------

(def ^:private heading-tags #{:h1 :h2 :h3 :h4 :h5 :h6 :p :div :span :td :th})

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
   (\"i 1\" -> \"I-1\", \"1a\" -> \"1A\", \"1(A)\" and \"1.A\" -> \"1A\")."
  [s]
  (-> s
      str/trim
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
               (re-find item-pattern (first cells))
               (every? #(< (count %) 200) cells))
      cells)))

(defn- mark-tables
  "Adds to each candidate heading :table, the index of the innermost table
   around it (nil outside tables), and :rank, how much it looks like the
   heading of a section:
     2 - outside tables, or a table that is nothing but this heading
     1 - in another table: one that lays out the filing itself, or an
         exhibit list
     0 - in a list of items, such as a table of contents or a
         cross-reference index: at least three different items and little
         text for each."
  [candidates flat-nodes]
  (let [spans (table-spans flat-nodes)
        innermost (fn [{:keys [node-index]}]
                    (:start (last (filter (fn [{:keys [start end]}] (< start node-index end))
                                          spans))))
        marked (mapv #(assoc % :table (innermost %)) candidates)
        rank (fn [table in-table]
               (let [node (nth flat-nodes table)
                     n (count (distinct (map :item-id in-table)))]
                 (cond
                   (and (>= n 3) (< (count (node-text node)) (* n 400))) 0
                   (heading-cells node) 2
                   :else 1)))
        ranks (into {nil 2}
                    (map (fn [[table in-table]] [table (rank table in-table)]))
                    (dissoc (group-by :table marked) nil))]
    (mapv #(assoc % :rank (ranks (:table %))) marked)))

(defn- table-heading
  "Completes a heading that is a table of its own with the title in a second
   cell: the title is read from both cells together and the body starts after
   the table. Other candidates are returned unchanged."
  [{:keys [title table rank] :as candidate} flat-nodes]
  (let [node (when (and table (= 2 rank) (str/blank? title)) (nth flat-nodes table))
        cells (some-> node heading-cells)]
    (if (= 2 (count cells))
      (assoc candidate
             :title (clean-title (nth (re-find item-pattern (str/join " " cells)) 2))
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

(defn- tidy-headings
  "Leaves out the item headings that do not begin a section. headings are
   maps with :item-id, :title and, from HTML, :rank (see mark-tables), in
   document order.
   - A heading marked as continued, when the item has one that is not.
   - The second and later of several headings of one item with no other item
     between them: page headers. Of different ranks, the highest counts.
     together? tells whether two of them are one heading found twice (nested
     elements); the last of those stands.
   - A heading whose title is that of another item, when the item also has a
     heading with its own title or none: \"Item 1. Financial Statements\",
     taken over from a 10-Q, in the financial statements of a 10-K. Within
     the item it names it is dropped; elsewhere it stays, without an
     :item-id, as the end of the section before it."
  [headings items-map together?]
  (let [named (memoize #(named-items % items-map))
        own-word (memoize (fn [id] (some->> (items-map id) label-words first (re-find #"^.{1,6}"))))
        own? (fn [{:keys [item-id title]}]
               (when-let [w (own-word item-id)]
                 (str/includes? (str/lower-case (str title)) w)))
        foreign? (fn [{:keys [item-id title] :as h}]
                   (and (items-map item-id) (not (own? h)) (seq (named title))))
        has (fn [pred] (set (map :item-id (filter pred headings))))
        titled (has #(or (own? %) (str/blank? (:title %))))
        begun (has #(not (continued? (:title %))))
        [kept] (reduce (fn [[out current] {:keys [item-id title] :as h}]
                         (cond
                           (and (titled item-id) (foreign? h))
                           (if (contains? (named title) current)
                             [out current]
                             [(conj out (assoc h :item-id nil)) nil])
                           (and (begun item-id) (continued? title)) [out current]
                           :else [(conj out h) item-id]))
                       [[] nil] headings)]
    (mapcat (fn [run]
              (if (:item-id (first run))
                (let [best (apply max (map #(:rank % 0) run))
                      [h & more] (filter #(= best (:rank % 0)) run)]
                  [(reduce (fn [h nxt] (if (together? h nxt) nxt (reduced h))) h more)])
                run))
            (partition-by :item-id kept))))

(defn- find-item-boundaries
  "Returns a seq of {:item-id :title :node-index :body-start} sorted by
   :node-index. Page headers and headings with another item's title do not
   count (see tidy-headings; the latter may stay as a boundary without an
   :item-id). Deduplicates by taking the *last* match per item-id to skip
   TOC entries. A match in a larger table (an exhibit list) only counts when
   the item has no other, and one in a list of items (a table of contents, a
   cross-reference index at the end) comes last (see mark-tables).

   :body-start is where the section body begins in the flat node sequence.
   For a genuine heading node (short text) the heading's own subtree is
   skipped so its text is not repeated at the start of the body; when the
   matching node is a large wrapper that contains the whole section, only
   the node itself is skipped.

   With :parts? true (10-Q), the most recent \"PART I\"/\"PART II\" heading
   is tracked and item ids are prefixed with it (\"I-2\", \"II-1A\"), so the
   Part I and Part II items that share a number both survive. :items-map
   (the form's item labels) helps resolve-letter-suffix read glued all-caps
   headings."
  ([flat-nodes] (find-item-boundaries flat-nodes {}))
  ([flat-nodes {:keys [parts? items-map]}]
   (let [candidates
         (:out
          (reduce
           (fn [{:keys [part] :as acc} [idx node]]
             (if-not (and (map? node) (heading-tags (:tag node)))
               acc
               (let [text (str/trim (leading-text node 500))
                     part-m (when (and parts? (< (count text) 100))
                              (re-find part-pattern text))
                     m (re-matcher item-pattern text)
                     [id title] (when (.find m) (heading-id+title m items-map))]
                 (cond
                   part-m (assoc acc :part (str/upper-case (nth part-m 1)))
                   id (update acc :out conj
                              {:item-id (cond-> (normalize-item-id id)
                                          parts? (with-part part))
                               :title (clean-title title)
                               :node-index idx
                               :body-start (if (< (count text) 200)
                                             (+ idx (subtree-node-count node))
                                             (inc idx))})
                   :else acc))))
           {:part nil :out []}
           (map-indexed vector flat-nodes)))
         {listed true headings false}
         (->> (mark-tables candidates flat-nodes)
              (map #(table-heading % flat-nodes))
              (group-by (comp zero? :rank)))
         no-text-between? (fn [a b]
                            (every? #(or (not (string? %)) (str/blank? (node-text %)))
                                    (subvec flat-nodes (:node-index a) (:node-index b))))
         {ends true starts false}
         (group-by (comp nil? :item-id)
                   (tidy-headings headings (or items-map {}) no-text-between?))]
     ;; keep last occurrence of each item-id (body heading, not TOC)
     (->> (concat listed (sort-by (juxt :rank :node-index) starts))
          (reduce (fn [acc x] (assoc acc (:item-id x) x)) {})
          vals
          (concat ends)
          (sort-by :node-index)))))

(defn- blank-tables
  "The text pieces of the flat node sequence (edgar.text/pieces) with those
   inside a table replaced by nil, except in tables around one of the
   boundaries: a heading set as a table, or a table that lays out the filing
   itself. Tables nested in those are judged on their own. Positions do not
   change."
  [pieces flat-nodes boundaries]
  (let [heading? (fn [{:keys [start end]}]
                   (some #(< start (:node-index %) end) boundaries))]
    (reduce (fn [pieces {:keys [start end]}]
              (reduce (fn [pieces i] (cond-> pieces (nth pieces i) (assoc i nil)))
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
   later one it must begin like the label of the item."
  [s pos label]
  (let [part (title-part (line-at s pos))
        same-line? (not (re-find #"\n\s*$" (subs s 0 pos)))
        word #(some->> (label-words %) first (re-find #"^.{1,6}"))
        labelled? (and label (= (word part) (word label)))]
    (when (and (<= 1 (count part) 200)
               (not (prose-start? part))
               (or labelled? (and same-line? (title-case? part))))
      part)))

(defn- more-title
  "The text at pos in s, white space included, that continues title, or nil:
   the rest of a word, what a title that stops in the middle needs, missing
   words of the item's label, or a second line in lower case."
  [s pos title label]
  (let [line (line-at s pos)
        known #(count (filter (set (label-words %)) (distinct (label-words label))))]
    (if (str/blank? line)
      (when-let [[_ space nxt] (re-find #"^(\s*?\n[^\S\n]*)(\S[^\n]*)" (subs s pos))]
        (let [part (title-part nxt)]
          (when (and (< (count part) 120)
                     (not (re-find #"[.:]$" title))
                     (or (and (dangling? title) (or (title-case? part) (re-find #"^\p{Ll}" part)))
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
  "The position after \"Item 1A.\" when a heading of the item is at pos in s,
   after a PART heading perhaps; else nil."
  [s pos item-id items-map]
  (let [bare #(str/replace % #"^[IVX]+-" "")
        pos (+ pos (count (re-find #"(?i)^\s*part\s+[IVX]+\s*\n\s*(?=item\b)" (subs s pos))))
        m (re-matcher item-pattern (subs s pos))]
    (when (.find m)
      (let [[id title] (heading-id+title m items-map)]
        (when (= (bare item-id) (bare (normalize-item-id id)))
          (- (+ pos (.end m 2)) (count title)))))))

(defn- later-title
  "The title of the first heading of the item within its text that has one,
   for a section that begins with an empty page header (\"Item 1\") and a
   note before the heading itself."
  [text item-id items-map]
  (some (fn [line]
          (when-let [pos (after-number line 0 item-id items-map)]
            (begin-title line pos (items-map item-id))))
        (re-seq #"(?im)^item\b[^\n]*" text)))

(defn- complete-title
  "Reads the title of an item again from s, the text of the document from its
   heading on. Returns {:title :end}, end being the position in s where the
   section begins, or nil when title, the one found first, is complete."
  [s title item-id items-map]
  (let [label (items-map item-id)
        start (after-number s 0 item-id items-map)
        ;; an empty heading, then the heading itself
        begin (when (and start (str/blank? title))
                (last (take 4 (take-while some? (iterate #(after-number s % item-id items-map) start)))))
        [found end] (if begin
                      (when-let [t (begin-title s begin label)] [t (+ begin (count t))])
                      (when-let [end (and start (title-end s start title))] [title end]))]
    (when found
      (let [[full end] (loop [title found, end end, n 0]
                         (if-let [more (when (< n 4) (more-title s end title label))]
                           (recur (str title more) (+ end (count more)) (inc n))
                           [title end]))]
        (when (not= full title)
          {:title (str/trim (str/replace full #"\s+" " ")) :end end})))))

(defn- finish-heading
  "[title body] of the item whose heading is at node-index: the title,
   completed if need be, and the pieces of text after it, up to end."
  [pieces {:keys [item-id title node-index body-start]} end items-map]
  (let [head (->> (range node-index end)
                  (filter #(nth pieces %))
                  (take 20)
                  (reductions (fn [{:keys [stop]} i]
                                (let [[break text] (nth pieces i)
                                      start (+ stop (count (text/separators break)))]
                                  {:index i :break break :text text :start start :stop (+ start (count text))}))
                              {:stop 0})
                  rest
                  vec)
        s (apply str (mapcat (fn [{:keys [break text]}] [(text/separators break) text]) head))
        done (complete-title s (text/decode-c1 title) item-id items-map)]
    (if-not done
      [title (subvec pieces (min body-start end) end)]
      (let [{:keys [index break text start]} (first (filter #(< (:end done) (:stop %)) head))]
        [(:title done)
         (cond
           (nil? index) (subvec pieces (min end (inc (:index (peek head)))) end)
           (<= (:end done) start) (subvec pieces index end)
           :else (assoc (subvec pieces index end) 0 [break (subs text (- (:end done) start))]))]))))

(defn- extract-items-html
  "Main HTML extraction path. Returns a map of item-id ->
   {:title \"...\" :text \"...\" :method :html-heading-boundaries}.
   Uses ALL boundaries for end-position calculation so that requesting only
   a subset of items does not cause a requested item's text to bleed into
   the next requested item (skipping unrequested boundaries in between).
   opts are passed to find-item-boundaries (:parts? for 10-Q); with
   :remove-tables? true, text in tables is left out, and so are items that
   only a table of contents names."
  ([tree target-ids] (extract-items-html tree target-ids {}))
  ([tree target-ids opts]
   (let [flat (flatten-nodes tree)
         found (find-item-boundaries flat opts)
         remove-tables? (:remove-tables? opts)
         all-boundaries (vec (if remove-tables? (remove (comp zero? :rank) found) found))
         pieces (cond-> (text/pieces tree)
                  remove-tables? (blank-tables flat all-boundaries))
         all-count (count all-boundaries)]
     (into {}
           (keep-indexed
            (fn [i {:keys [item-id] :as boundary}]
              (when (target-ids item-id)
                (let [next-idx (when (< (inc i) all-count)
                                 (:node-index (nth all-boundaries (inc i))))
                      end-idx (or next-idx (count flat))
                      items-map (or (:items-map opts) {})
                      [title body] (finish-heading pieces boundary end-idx items-map)
                      text (text/join-pieces body)]
                  [item-id {:title (if (str/blank? title)
                                     (or (later-title text item-id items-map) title)
                                     title)
                            :text text
                            :method :html-heading-boundaries}])))
            all-boundaries)))))

;;; ---------------------------------------------------------------------------
;;; Plain-text item boundary detection (pre-2000 filings)
;;; ---------------------------------------------------------------------------

(def ^:private text-item-pattern
  "Plain-text item heading: a whole line \"ITEM <id>[.:-] <title>\", or
   \"ITEMS 1 AND 2. <title>\". The id is matched atomically and the title must
   not start with a lower-case letter, so wrapped prose lines such as
   \"Item 7 of this Form 10-K under the heading ...\" are not headings."
  (let [id (item-id-regex "[IVX]+[ \\t]*-[ \\t]*")
        more (more-ids-regex "[ \\t]")]
    (re-pattern (str "(?im)^[ \\t]*ITEM(?:[ \\t]+|S[ \\t]+(?=" id more "))"
                     "((?>" id "))(?:" more ")?+"
                     "[ \\t]*+[.:\\-–—]?+[ \\t]*+(?!(?-i:[a-z]))([^\\r\\n]{0,200})$"))))

(def ^:private text-part-pattern
  "Plain-text PART heading at the start of a line."
  #"(?im)^[ \t]*PART[ \t]+(I{1,3}|IV)\b")

(defn- heading-matches
  "All item headings of a plain text as {:id :title :start :end}."
  [^String text items-map]
  (let [^java.util.regex.Matcher m (re-matcher text-item-pattern text)]
    (loop [acc []]
      (if (.find m)
        (let [[id title] (heading-id+title m items-map)]
          (recur (conj acc {:id id :title title :start (.start m) :end (.end m)})))
        acc))))

(defn- part-starts
  "[start part] of each PART heading of a plain text, in order."
  [^String text]
  (let [^java.util.regex.Matcher m (re-matcher text-part-pattern text)]
    (loop [acc []]
      (if (.find m)
        (recur (conj acc [(.start m) (str/upper-case (.group m 1))]))
        acc))))

(defn- extract-items-text
  "Extract item sections from plain-text filing content using regex boundaries.
   Returns a map of item-id ->
   {:title \"...\" :text \"...\" :method :plain-text-regex} for the ids in
   target-ids.

   Every item heading line delimits a section, whether requested or not, so
   a requested item's text never runs into the next item; page headers that
   repeat a heading do not (see tidy-headings). With :parts? true
   (10-Q), ids are prefixed with the most recent PART heading (\"I-2\");
   :items-map is passed to resolve-letter-suffix.

   The heading line itself (\"ITEM 7. MD&A\") is excluded from :text — only
   the body content between consecutive headings is returned, consistent with
   the HTML path where heading nodes are not included in :text."
  ([text target-ids] (extract-items-text text target-ids {}))
  ([text target-ids {:keys [parts? items-map]}]
   (let [parts (when parts? (part-starts text))
         part-at (fn [pos]
                   (some->> parts
                            (take-while #(< (first %) pos))
                            last second))
         matches (for [{:keys [id title start end]} (heading-matches text items-map)]
                   {:item-id (cond-> (normalize-item-id id)
                               parts? (with-part (part-at start)))
                    :title (str/trim title)
                    :start start
                    :end end})
         matches (tidy-headings matches (or items-map {}) (constantly false))]
     (into {}
           (for [[{:keys [item-id title start end]} next-m] (partition-all 2 1 matches)
                 :when (target-ids item-id)]
             (let [body-end (if next-m (:start next-m) (count text))
                   head (subs text start (min body-end (+ end 1500)))
                   done (complete-title head title item-id (or items-map {}))
                   title (:title done title)
                   body (str/trim (subs text (if done (+ start (:end done)) end) body-end))]
               [item-id {:title title
                         :text body
                         :method :plain-text-regex}]))))))

;;; ---------------------------------------------------------------------------
;;; Main extraction API
;;; ---------------------------------------------------------------------------

(defn extract-items
  "Extract item sections from a filing.
   Returns a map of item-id -> {:title \"...\" :text \"...\" :method ...}.

   filing  : filing metadata map (from edgar.filings/get-filings)
   Options:
     :items          - set of item ids to extract e.g. #{\"7\" \"1A\"} (default: all)
     :remove-tables? - leave out the text of <table> elements, except item
                       headings set as a table (default: false; no effect
                       on plain-text filings)

   A combined heading such as \"Items 1 and 2. Business and Properties\" is
   returned under its first item (\"1\"); there is no \"2\" then.

   Form types without an item list of their own use their base form's:
   10-K405, 10-KT and 10-KT405 the 10-K items, 10-KSB40 the 10-KSB items,
   10-QT and 10-QSB the 10-Q items; amendments (/A) their base form's.

   10-Q item ids carry their part: \"I-1\" ... \"I-4\", \"II-1\" ... \"II-6\"
   (\"I-2\" is MD&A, \"II-1A\" Risk Factors). User-supplied ids are
   normalized, so \"i 2\" and \"ii-1a\" work too.

   Example:
     (extract-items f :items #{\"7\" \"1A\"} :remove-tables? true)
     ;=> {\"7\"  {:title \"Management's Discussion...\" :text \"...20k chars...\"
     ;            :method :html-heading-boundaries}
     ;    \"1A\" {:title \"Risk Factors\" :text \"...\" :method :html-heading-boundaries}}"
  [filing & {:keys [items remove-tables?] :or {remove-tables? false}}]
  (let [form (:form filing)
        items-map (items-for-form form)
        opts {:parts? (= "10-Q" (form-family form))
              :items-map items-map}
        target-ids (if items
                     (set (map normalize-item-id items))
                     (set (keys items-map)))
        html (filing/filing-html filing)]
    (cond
      ;; modern HTML path
      (tables/html-content? html)
      (let [tree (-> html hickory/parse hickory/as-hickory)]
        (extract-items-html tree target-ids (assoc opts :remove-tables? remove-tables?)))

      ;; plain-text path — either filing-html returned raw text, or no html at all
      :else
      (let [text (if (and html (not (str/blank? html)))
                   html
                   (filing/filing-text filing))]
        (if (str/blank? text)
          {}
          (extract-items-text text target-ids opts))))))

(defn extract-item
  "Extract a single item section from a filing.
   Returns {:title \"...\" :text \"...\" :method ...} or nil."
  [filing item-id]
  (get (extract-items filing :items #{item-id}) (normalize-item-id item-id)))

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
                       headings set as a table (default: false)
     :skip-existing? - skip if output file already exists (default: true)"
  [filing-seq output-dir & {:keys [items remove-tables? skip-existing?]
                            :or {remove-tables? false skip-existing? true}}]
  (fs/create-dirs output-dir)
  (doall
   (for [f filing-seq
         :let [acc (:accessionNumber f)
               out-file (fs/path output-dir (str acc ".edn"))]
         :when (or (not skip-existing?) (not (fs/exists? out-file)))]
     (try
       (let [extracted (extract-items f :items items :remove-tables? remove-tables?)]
         (spit (str out-file) (pr-str extracted))
         {:accession-number acc :status :ok :items (keys extracted)})
       (catch Exception e
         {:accession-number acc :status :error :message (.getMessage e)})))))
