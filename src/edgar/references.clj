(ns edgar.references
  "Internal: items whose text is in another document (\"incorporated by
   reference to pages 18 through 22 of the 1997 Annual Report\") or in another
   place of the filing (\"attached as Appendix B\"), and Management's Discussion
   and Analysis there, used by edgar.extract. Not part of the public API."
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
                   "|\\b(?:share|stock)(?:holders|owners)['’`]?s?['’`]?\\s+report\\b"
                   ;; Pfizer: \"our 2008 Financial Report\"
                   "|(?<=\\b(?:19|20)\\d\\d\\s)financial\\s+report\\b(?!\\s+on\\b)"
                   "|\\bexhibit\\s+(?:no\\.?\\s*|number\\s+)?\\(?13\\b")))

(def ^:private proxy-statement
  #"(?i)\bproxy\s+(?:and\s+information\s+|soliciting\s+|solicitation\s+)?(?:statement|material|circular)|\binformation\s+statement\b|\bthe\s+(?-i:Proxy)\b")

(def ^:private exhibit
  #"(?i)\bexhibit\s+(?:no\.?\s*)?\(?\d")

(def ^:private same-document
  "Another place of the filing itself: \"Appendix B\", \"page F-2\", \"pages 9
   through 25 of this report\"."
  (re-pattern (str "(?i)\\bappendix\\s+(?-i:[A-Z])\\b"
                   "|\\b(?:pages?|pp?\\.)\\s+(?-i:[A-Z]{1,2})-\\d"
                   "|\\bpages?\\s+\\d[^.]{0,60}\\b(?:herein\\b(?!\\s+by)|(?:of|in|to)\\s+this\\s+(?:annual\\s+)?(?:report|form|filing|document)\\b)"
                   "|\\bin\\s+this\\s+(?:annual\\s+report|report|form)\\b[^.]{0,120}\\bpages?\\s+\\d")))

(def ^:private referring
  "The words of a reference: \"is incorporated herein by reference\", \"appears
   on\", \"see\", \"pages 15 through 27\"."
  (re-pattern (str "(?i)\\bincorporated\\b[^.]{0,80}?\\breference\\b|\\bby\\s+(?:this\\s+)?reference\\b"
                   "|\\b(?:appears?|appearing|contained|included|presented|set\\s+forth|find|found|located|shown|reported|captioned"
                   "|refer(?:ence)?|see|provided|described|under\\s+the\\s+(?:caption|heading)|pages?\\s+(?:(?-i:[A-Z]{1,2})-)?\\d+)\\b")))

(defn- sentences [text]
  (str/split (str/trim (str/replace text #"\s+" " "))
             #"(?<=[a-z\d)\"”’][.;])(?<!\b(?:Inc|Corp|Co|No|Nos|Ltd|pp|Mr|Dr|St)\.)\s+(?=[\"“(]?[A-Z])"))

(defn- sentence-target
  "The document that a sentence refers to, the first one it names, or nil."
  [sentence]
  (if (re-find referring sentence)
    (let [position (fn [re]
                     (let [m (re-matcher re sentence)]
                       (when (.find m) (.start m))))
          report (position annual-report)
          proxy (position proxy-statement)]
      (cond
        (and report (or (nil? proxy) (< report proxy))) :annual-report
        proxy :proxy
        (re-find exhibit sentence) :exhibit
        (re-find same-document sentence) :same-document))
    (when (re-find #"(?i)\battached\b.*\bappendix\s+(?-i:[A-Z])\b" sentence)
      :same-document)))

(defn- size [s] (count (re-seq #"\S+" s)))

(defn- figures?
  "True for a text with amounts in it, as those of a table: it is more than a
   reference to another page."
  [text]
  (<= 8 (count (remove #(re-matches #"(?:19|20)\d\d[,.]*" %)
                       (re-seq #"(?<!\S)[$(]*\d[\d,.]{2,}(?=[)%]*(?:\s|$))" text)))))

(defn- incorporated?
  "True for a sentence that says that the whole item is somewhere else: \"The
   information required by this item is incorporated by reference to ...\"."
  [sentence]
  (boolean (re-find #"(?i)^\W*(?:(?:the\s+)?information\s+(?:required|called\s+for|set\s+forth|contained|appearing)|incorporated|the\s+(?:section|material|discussion))\b.*\bby\s+reference\b"
                    sentence)))

(defn refers-to
  "Where the text of an item is when the item itself only refers to it:
   :annual-report, :proxy, :exhibit or, elsewhere in the filing, :same-document;
   nil when the item has its text. That is when at least half of the words are
   in sentences that refer to such a place. For the MD&A (mda? true), the first
   sentence is enough in a short text: what follows it is a statement on
   forward-looking information or the like. It is enough in a longer one when
   it says that the information is incorporated by reference. Another place of
   the filing only counts when the first sentence names it, and not beside a
   table of figures. The introduction
   to the next part of a filing, below a PART heading, does not count, nor do
   the signatures."
  [text mda?]
  (let [size-limit 4000
        n (count text)]
    (when (< n (if mda? 10000 size-limit))
      (let [text (first (str/split text #"(?m)^[ \t]*(?:(?i:part)[ \t]+[IV]+\b(?![ \t]+[a-z])|(?i:signatures?)[ \t]*$)" 2))
            ss (sentences text)]
        (if (< n size-limit)
          (let [targets (map sentence-target ss)
                referred (reduce + (map #(if %2 (size %1) 0) ss targets))]
            (when (or (and mda? (first targets))
                      (and (pos? referred) (<= (size text) (* 2 referred))))
              (or (some #{:annual-report :proxy :exhibit} targets)
                  ;; more easily named in passing: the first sentence must do so
                  (when (and (= :same-document
                                (or (some (fn [[s target]] (when (< 5 (size s)) (or target :none)))
                                          (map vector ss targets))
                                    (first targets)))
                             (not (figures? text)))
                    :same-document))))
          (when (some-> (first ss) incorporated?)
            (sentence-target (first ss))))))))

(def ^:private only-pages
  "A text that is nothing but the pages of an index, \"....... -- 20-44 --\",
   after the end of the title perhaps. Group 1 is the pages."
  #"(?s)(?:[^\d.]{0,60}?(?:\.\s?){3,}|[\s.\-–—]*+)[\s.\-–—]*?(\d{1,3}\s*[-–—]{1,2}\s*\d{1,3})[\s.\-–—]*")

(defn index-pages
  "The pages of an index entry that says nothing else, as words that mda-span
   reads (\"pages 20-44\"), or nil."
  [text]
  (when-let [[_ pages] (when (< (count text) 300) (re-matches only-pages text))]
    (str "pages " (str/replace pages #"[-–—]+" "-"))))

;;; ---------------------------------------------------------------------------
;;; Management's Discussion and Analysis in an annual report
;;; ---------------------------------------------------------------------------

(def ^:private mda-heading
  "The heading of the MD&A in an annual report, or its beginning when it is
   set in several lines."
  (re-pattern
   (str "(?i)^[^\\p{L}\"“]{0,12}(?:"
        "(?:financial\\s+review\\s+including\\s+|[\\p{L}'‘’]+\\s+(?:&|and)\\s+)?(?:management|trustees?)['‘’`]?\\s?s?['‘’`]?\\s+"
        "(?:discussion|financial\\s+(?:review|discussion|analysis)|review|analysis|assessment\\s+of\\s+operations)\\b"
        "|discussion\\s+(?:and|&)\\s+analysis\\s*(?:$|of\\b)"
        ")")))

(def ^:private review-heading
  "Headings that an MD&A may have instead, but other texts too, such as a part
   of the letter to shareholders."
  #"(?i)^[^\p{L}\"“]{0,12}(?:financial\s+review\b|review\s+of\s+(?:operations|financial))")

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
        "|index\\s+to\\s+(?:the\\s+)?(?:consolidated\\s+)?financial\\s+statements|appendix\\s+[A-Z]\\W*$"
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
   and neither within a sentence nor the beginning of one."
  [lines i]
  (let [{:keys [text below?]} (nth lines i)
        below (get lines (inc i))
        above (when (and below? (pos? i)) (:text (nth lines (dec i))))]
    (and (< (count text) 220)
         (not (re-find #"[,;]$" text))
         (not (re-find #"(?i)\bexhibit\b|\bincorporated\b" text))
         (not (re-find #"\b(?:is|are|was|were|has|have|had|should|will|which|that|for (?:additional|further|more)|contains?|includes?|on pages?)\b" text))
         (not (and (re-find #"\p{Ll}\.$" text) (< 40 (count text))))
         ;; this line goes on in the one below: "... Analysis" / "discusses the"
         (not (and (:below? below) (< 45 (count (:text below)))
                   (re-find #"^(?!(?:and|of|or|the|financial|condition|results?|operations?)\b)\p{Ll}" (:text below))))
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

(defn- in-contents?
  "True for a line of a table of contents without page numbers: the headings
   of the financial statements and the reports on them follow at once."
  [lines i]
  (<= 2 (count (filter #(some->> (get lines (+ i %)) :text (re-find statements-heading)) (range 1 7)))))

(defn- end-headings
  "The lines of the headings that end an MD&A, in order. ends? tells whether
   another line does."
  [lines ends?]
  (let [near 200
        statements (into (set (headings lines statements-heading))
                         (filter #(ends? (nth lines %)))
                         (range (count lines)))
        data (headings lines data-heading)
        ends (conj (into (sorted-set) (concat statements data)) (count lines))]
    (filter #(or (statements %) (<= (- (first (subseq ends > %)) %) near))
            (butlast ends))))

(defn- repeated-headers
  "The keys of the headings that stand on several pages."
  [lines starts]
  (into #{} (keep (fn [[k n]] (when (< 2 n) k)))
        (frequencies (map #(header-key (nth lines %)) starts))))

(defn- section-by-headings
  "[first last] line of the MD&A, last exclusive: from its heading to the one
   of another section, page headers that repeat the heading being part of it."
  [lines starts ends]
  (let [repeated (repeated-headers lines starts)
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
    (when-not (re-find #"(?i)\b(?:beginning|begins|starting|starts|commencing|commences) (?:at|on|with) page" reference)
      (first (pages/merge-ranges (pages/named-ranges reference))))))

(defn- first-header
  "The first of the page headers that go on to the start line, or start
   itself: a reference may name a page in the middle of the section."
  [lines starts start]
  (let [k (header-key (nth lines start))]
    (if ((repeated-headers lines starts) k)
      (reduce (fn [start i] (if (< (- start i) 150) i (reduced start)))
              start
              (rseq (filterv #(and (< % start) (= k (header-key (nth lines %)))) starts)))
      start)))

(defn- mda-words?
  "True when the lines from a to b read like an MD&A."
  [lines a b]
  (let [text (str/lower-case (str/join " " (map :text (subvec lines a b))))]
    (<= 4 (count (filter #(re-find % text)
                         [#"\bcompared (?:to|with)\b" #"\bliquidity\b" #"\bresults of operations\b"
                          #"\bnet (?:income|loss|earnings)\b" #"\b(?:increased|decreased)\b"
                          #"\bprimarily (?:due|as a result|because|attributable)|\b(?:mainly|primarily)\b"])))))

(defn- section-by-pages
  "[first last] line of the pages that the reference names, or nil when the
   pages are not known. The section begins at the heading of an MD&A on the
   first page, and ends before the financial statements when they begin on the
   last page. Of a single page, only the beginning counts: \"See page F-2\". When
   no heading is there and heading? is false, the section is all of the pages,
   if they read like an MD&A."
  [lines page reference starts ends heading?]
  (let [[from to] (referred-pages reference)]
    (when (and from (page from) (page to))
      (let [line-at (fn [pos] (count (take-while #(< (:start %) pos) lines)))
            a (line-at (:start (page from)))
            b (line-at (:end (page from)))
            last-line (line-at (:start (page to)))
            end (line-at (:end (page to)))
            start (first (filter #(<= (- a 2) % b) starts))
            cut (fn [start] (or (first (filter #(and (< start %) (<= last-line % end)) ends)) end))
            enough (fn [[from to :as span]]
                     (when (and from (<= least-words (words-between lines from to))) span))]
        (cond
          (and start (= from to)) (or (section-by-headings lines (filterv #(<= (first-header lines starts start) %) starts) ends)
                                      (enough [start (cut start)]))
          start (enough [start (cut start)])
          (and (not heading?) (not= from to))
          (when-let [[from to :as span] (enough [a (cut a)])]
            (when (mda-words? lines from to) span)))))))

(defn mda-span
  "The {:start :end} of Management's Discussion and Analysis in an annual
   report, or in the lines of a filing after the item that refers to it,
   positions of its lines (edgar.pages/lines or text-lines), or nil. page is the
   page map of the document, reference the text of the item: the pages it names
   say where the section ends, else the headings do. In a filing, given ends?,
   which tells the other lines that end it, the section must read like an
   MD&A."
  ([lines page reference] (mda-span lines page reference nil))
  ([lines page reference ends?]
   (let [reference (or (index-pages reference) reference)
         named (headings lines mda-heading)
         reviews (when (empty? named) (headings lines review-heading))
         starts (filterv #(not (or (contents-entry? lines %) (in-contents? lines %)))
                         (or (seq named) reviews))
         ends (vec (end-headings lines (or ends? (constantly false))))]
     (when-let [[from to] (or (section-by-pages lines page reference starts ends true)
                              (section-by-headings lines starts ends)
                              (section-by-pages lines page reference starts ends false))]
       (when (or (nil? ends?) (mda-words? lines from to))
         {:start (:start (nth lines from))
          :end (:end (nth lines (dec to)))})))))
