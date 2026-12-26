(ns edgar.references
  "Internal: items whose text is in another document (\"incorporated by
   reference to pages 18 through 22 of the 1997 Annual Report\"), and
   Management's Discussion and Analysis within that annual report, used by
   edgar.extract. Not part of the public API."
  (:require [clojure.string :as str]
            [edgar.pages :as pages]))

;;; ---------------------------------------------------------------------------
;;; What an item refers to
;;; ---------------------------------------------------------------------------

(def ^:private annual-report
  "The annual report to shareholders, not \"this Annual Report\", the \"Annual
   Report on Form 10-K\" or the \"annual report on internal control\"."
  (re-pattern (str "(?i)(?<!\\bthis )\\bannual\\s+(?:financial\\s+)?reports?\\b"
                   "(?!\\s+(?:(?:on|of|in|under|and)\\s+)?(?:the\\s+|this\\s+|its\\s+)?(?:\\(?form\\b|internal\\b|management|10-K|does\\b|shall\\b))"
                   "|\\bannual\\s+(?:share|stock)(?:holders|owners)['’`]?s?['’`]?\\s+report"
                   "|\\breports?\\s+to\\s+(?:our\\s+|its\\s+|the\\s+)?(?:share|stock)(?:holders|owners)"
                   "|\\bexhibit\\s+(?:no\\.?\\s*|number\\s+)?\\(?13\\b")))

(def ^:private proxy-statement
  #"(?i)\bproxy\s+(?:and\s+information\s+|soliciting\s+|solicitation\s+)?(?:statement|material|circular)|\binformation\s+statement\b|\bthe\s+(?-i:Proxy)\b")

(def ^:private exhibit
  #"(?i)\bexhibit\s+(?:no\.?\s*)?\(?\d")

(def ^:private referring
  "The words of a reference: \"is incorporated herein by reference\", \"appears
   on\", \"see\", \"pages 15 through 27\"."
  (re-pattern (str "(?i)\\bincorporated\\b[^.]{0,80}?\\breference\\b|\\bby\\s+(?:this\\s+)?reference\\b"
                   "|\\b(?:appears?|appearing|contained|included|presented|set\\s+forth|find|found|located|shown|reported|captioned"
                   "|refer(?:ence)?|see|provided|described|under\\s+the\\s+(?:caption|heading)|pages?\\s+\\d+)\\b")))

(defn- sentences [text]
  (str/split (str/trim (str/replace text #"\s+" " "))
             #"(?<=[a-z\d)\"”’][.;])(?<!\b(?:Inc|Corp|Co|No|Nos|Ltd|pp|Mr|Dr)\.)\s+(?=[\"“(]?[A-Z])"))

(defn- sentence-target
  "The document that a sentence refers to, the first one it names, or nil."
  [sentence]
  (when (re-find referring sentence)
    (let [position (fn [re]
                     (let [m (re-matcher re sentence)]
                       (when (.find m) (.start m))))
          report (position annual-report)
          proxy (position proxy-statement)]
      (cond
        (and report (or (nil? proxy) (< report proxy))) :annual-report
        proxy :proxy
        (re-find exhibit sentence) :exhibit))))

(defn- size [s] (count (re-seq #"\S+" s)))

(defn refers-to
  "The document that has the text of an item in place of the filing itself:
   :annual-report, :proxy or :exhibit, or nil. That is when at least half of
   the words of the text are in sentences that refer to another document. For
   the MD&A (mda? true), the first sentence is enough in a short text: what
   follows it is a statement on forward-looking information or the like. The
   introduction to the next part of a filing, below a PART heading, does not
   count, nor do the signatures."
  [text mda?]
  (when (< (count text) 4000)
    (let [text (first (str/split text #"(?m)^[ \t]*(?:(?i:part)[ \t]+[IV]+\b(?![ \t]+[a-z])|(?i:signatures?)[ \t]*$)" 2))
          ss (sentences text)
          targets (map sentence-target ss)
          referred (reduce + (map #(if %2 (size %1) 0) ss targets))]
      (when (or (and mda? (first targets))
                (and (pos? referred) (<= (size text) (* 2 referred))))
        (first (keep identity targets))))))

;;; ---------------------------------------------------------------------------
;;; Management's Discussion and Analysis in an annual report
;;; ---------------------------------------------------------------------------

(def ^:private mda-heading
  "The heading of the MD&A in an annual report, or its beginning when it is
   set in several lines."
  (re-pattern
   (str "(?i)^[^\\p{L}\"“]{0,12}(?:"
        "(?:financial\\s+review\\s+including\\s+|[\\p{L}'‘’]+\\s+(?:&|and)\\s+)?management['‘’`]?\\s?s?['‘’`]?\\s+"
        "(?:discussion|financial\\s+(?:review|discussion|analysis)|review|analysis|assessment\\s+of\\s+operations)\\b"
        "|discussion\\s+(?:and|&)\\s+analysis\\s*(?:$|of\\b)|financial\\s+review\\b|review\\s+of\\s+(?:operations|financial)"
        ")")))

(def ^:private statements-heading
  "The headings of the financial statements, their notes and the reports on
   them, which follow the MD&A in an annual report."
  (re-pattern
   (str "(?i)^(?!.*\\b(?:selected|summary|highlights|analysis|discussion|review|standards?|data|items)\\b)[^\\p{L}\"“]{0,12}(?:"
        "(?:reports?|statements?)\\s+(?:of|by|on)\\s+(?:the\\s+)?(?:independent|management|auditors?|ernst|kpmg|deloitte|arthur|price|coopers)"
        "|independent\\s+(?:public\\s+)?(?:auditors?|accountants?)['’`]?\\s?s?['’`]?\\s+report|auditors?['’`]?\\s?s?['’`]?\\s+report"
        "|management['’`]?\\s?s?['’`]?\\s+(?:annual\\s+)?(?:report|responsibility|statement)\\b"
        "|(?:consolidated\\s+|condensed\\s+|comparative\\s+|combined\\s+)*(?:statements?|balance\\s+sheets?)\\s*(?:$|of\\s+(?:consolidated\\s+)?(?:income|operations|earnings|financial|condition|cash|(?:share|stock)|changes|comprehensive|assets)|(?:(?:as\\s+of|at)\\s+)?(?:december|june|september|march|january)\\b)"
        "|notes\\s+to\\s+(?:the\\s+)?(?:consolidated|financial|combined)"
        "|(?:audited\\s+|consolidated\\s+)*financial\\s+statements\\s*$"
        ")")))

(def ^:private data-heading
  "Headings that also stand within an MD&A: they only end it when the
   financial statements or another such heading follow soon."
  (re-pattern
   (str "(?i)^[^\\p{L}\"“]{0,12}(?:"
        "(?:selected|summary|supplement\\w+|unaudited)\\s+(?:of\\s+)?(?:\\w+\\s+){0,2}(?:financial|quarterly)"
        "|quarterly\\s+(?:\\w+\\s+){0,2}(?:data|information|results)"
        "|\\w+[- ]year\\s+(?:\\w+\\s+){0,3}(?:summary|record)"
        "|(?:shareholders?|stockholders?|investors?|corporate|company)['’`]?\\s?s?['’`]?\\s+information"
        "|(?:board\\s+of\\s+)?directors\\s+and\\b|(?:common\\s+)?(?:stock\\s+)?market\\s+(?:for|price)"
        ")")))

(defn text-lines
  "The lines of a plain text that are not blank, as {:start :end :text :below?},
   positions of characters. Lines with nothing but a tag are left out; below?
   is true for a line right below another one."
  [^String text]
  (let [m (re-matcher #"(?m)^(.*)$" text)]
    (loop [out (transient []), below? false]
      (if (.find m)
        (let [line (.group m 1)]
          (if (or (str/blank? line) (re-matches #"(?i)\s*(?:</?[a-z][^<>]*>\s*\d*\s*)+" line))
            (recur out false)
            (recur (conj! out {:start (.start m) :end (.end m) :below? below?
                               :text (str/trim (str/replace line #"\s+" " "))})
                   true)))
        (persistent! out)))))

(defn text-breaks
  "The positions of the page breaks (<PAGE>) of a plain text."
  [text]
  (let [m (re-matcher #"(?im)^[ \t]*<PAGE>" text)]
    (loop [out (sorted-set)]
      (if (.find m) (recur (conj out (.start m))) out))))

(defn- heading?
  "True when the line at i, which has the words of a heading, is one: short,
   and not within a sentence."
  [lines i]
  (let [{:keys [text below?]} (nth lines i)
        above (when (and below? (pos? i)) (:text (nth lines (dec i))))]
    (and (< (count text) 220)
         (not (re-find #"[,;]$" text))
         (not (re-find #"\b(?:is|are|was|were|has|have|had|should|will|which|that|for (?:additional|further|more)|contains?|includes?|on pages?)\b" text))
         (not (and (re-find #"\p{Ll}\.$" text) (< 40 (count text))))
         ;; the line above goes on in this one
         (not (and above (< 45 (count above)) (re-find #"\p{Ll}" above) (re-find #"[\p{L}\d,]$" above))))))

(defn- headings [lines re]
  (filterv #(and (re-find re (:text (nth lines %))) (heading? lines %)) (range (count lines))))

(defn- header-key
  "What page headers with the same heading have in common."
  [line]
  (-> (:text line)
      str/lower-case
      (str/replace #"\bcontinued\b|[^\p{L}]+" "")))

(defn- words-between [lines from to]
  (reduce + 0 (map #(size (:text (nth lines %))) (range from to))))

(def ^:private least-words
  "Fewer words than that after a heading are an entry of a table of contents."
  300)

(defn- numbered? [line]
  (boolean (re-find #"^\d|(?:\d|\.\s?\.)$" (:text line))))

(defn- contents-entry?
  "True for a line with a number that has another one soon after it: \"Report
   of Management 45\"."
  [lines i]
  (and (numbered? (nth lines i))
       (boolean (some #(some-> (get lines (+ i %)) numbered?) [1 2 3]))))

(defn- end-headings
  "The lines of the headings that end an MD&A, in order."
  [lines]
  (let [near 200
        statements (set (headings lines statements-heading))
        data (headings lines data-heading)
        ends (conj (into (sorted-set) (concat statements data)) (count lines))]
    (filter #(or (statements %) (<= (- (first (subseq ends > %)) %) near))
            (butlast ends))))

(defn- section-by-headings
  "[first last] line of the MD&A, last exclusive: from its heading to the one
   of another section, page headers that repeat the heading being part of it."
  [lines starts]
  (let [ends (end-headings lines)
        repeated (into #{} (keep (fn [[k n]] (when (< 2 n) k)))
                       (frequencies (map #(header-key (nth lines %)) starts)))
        next-end (fn [i] (or (first (drop-while #(<= % i) ends)) (count lines)))]
    (some (fn [i]
            (let [k (header-key (nth lines i))
                  end (loop [end (next-end i)]
                        (let [again (when (repeated k)
                                      (last (filter #(and (< end % (+ end 150)) (= k (header-key (nth lines %)))) starts)))]
                          (if again (recur (next-end again)) end)))]
              (when (<= least-words (words-between lines i end))
                [i end])))
          (concat (remove #(numbered? (nth lines %)) starts)
                  (filter #(numbered? (nth lines %)) starts)))))

(defn- referred-pages
  "[first last] page of the first pages that a reference names, nil when it
   only says where they begin."
  [reference]
  (let [reference (str/replace reference #"\s+" " ")]
    (when-not (re-find #"(?i)\b(?:beginning|begins|starting|starts|commencing) (?:at|on|with) page" reference)
      (first (pages/merge-ranges (pages/named-ranges reference))))))

(defn- section-by-pages
  "[first last] line of the pages that the reference names, or nil when the
   pages are not known, or no heading of an MD&A is on the first one. The
   section begins there, and ends before the financial statements when they
   begin on the last page."
  [lines page reference starts]
  (let [[from to] (referred-pages reference)]
    (when (and from (page from) (page to))
      (let [line-at (fn [pos] (count (take-while #(< (:start %) pos) lines)))
            first-page (page from)
            last-page (page to)
            a (line-at (:start first-page))
            b (line-at (:end first-page))
            start (first (filter #(<= (- a 2) % b) starts))
            end (line-at (:end last-page))
            cut (when start
                  (first (filter #(and (< start %) (<= (line-at (:start last-page)) % end))
                                 (end-headings lines))))]
        (when (and start (<= least-words (words-between lines start (or cut end))))
          [start (or cut end)])))))

(defn mda-span
  "The {:start :end} of Management's Discussion and Analysis in an annual
   report, positions of its lines (edgar.pages/lines or text-lines), or nil.
   page is the page map of the annual report, reference the text of the item
   that refers to it: the pages it names say where the section ends, else the
   headings of the annual report do."
  [lines page reference]
  (let [starts (remove #(contents-entry? lines %) (headings lines mda-heading))]
    (when-let [[from to] (or (section-by-pages lines page reference starts)
                             (section-by-headings lines starts))]
      {:start (:start (nth lines from))
       :end (:end (nth lines (dec to)))})))
