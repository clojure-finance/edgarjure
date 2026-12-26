(ns edgar.pages
  "Internal: the printed pages of a filing or an exhibit, and the page
   references of a cross-reference index (\"Item 7. Management's Discussion and
   Analysis 18-49\"), used by edgar.extract and edgar.references. Not part of
   the public API.

   Positions are those of the text pieces of a document (edgar.text/pieces); in
   plain text, those of characters (edgar.references/text-lines). A page is
   [prefix number], [\"\" 21] or [\"A-\" 2]."
  (:require [clojure.string :as str]))

;;; ---------------------------------------------------------------------------
;;; Lines and page breaks
;;; ---------------------------------------------------------------------------

(defn lines
  "The lines of a document as {:start :end :text}, the positions of the pieces
   of each, :end exclusive."
  [pieces]
  (let [out (java.util.ArrayList.)
        sb (StringBuilder.)
        finish (fn [start end]
                 (when start (.add out {:start start :end end :text (str sb)}))
                 (.setLength sb 0))]
    (loop [i 0, start nil, end nil]
      (if (< i (count pieces))
        (if-let [[break ^String text] (nth pieces i)]
          (if (or (nil? start) (< 1 (long break)))
            (do (finish start end)
                (.append sb text)
                (recur (inc i) i (inc i)))
            (do (when (= 1 (long break)) (.append sb " "))
                (.append sb text)
                (recur (inc i) start (inc i))))
          (recur (inc i) start end))
        (finish start end)))
    (vec out)))

(defn break-positions
  "The positions of the page breaks: rules, and elements with a page-break
   style. A break after an element is at its end. subtree-end gives the
   position after the content of the element at a position."
  [flat-nodes subtree-end]
  (into (sorted-set)
        (keep-indexed
         (fn [i node]
           (when (map? node)
             (let [style (str (get-in node [:attrs :style]))]
               (cond
                 (= :hr (:tag node)) i
                 (re-find #"(?i)(?:page-)?break-before\s*:\s*(?:always|page)" style) i
                 (re-find #"(?i)(?:page-)?break-after\s*:\s*(?:always|page)" style) (subtree-end i))))))
        flat-nodes))

;;; ---------------------------------------------------------------------------
;;; Printed page numbers
;;; ---------------------------------------------------------------------------

(defn- numbers-of
  "What a line can be as a page number, alone or with a page header or footer
   (\"21\", \"- F-3 -\", \"18 Fifth Third Bancorp\", \"22 2025 FORM 10-K\",
   \"Apple Inc. | 25\"):
   {:page :frame}, frame being the text around the number."
  [text]
  (when (< (count text) 120)
    (let [found (fn [[_ before prefix n after]]
                  (when n
                    {:page [(str prefix) (parse-long n)]
                     :frame (str/replace (str before "#" after) #"\d+" "0")}))]
      (distinct
       (keep identity
             [(found (re-matches #"((?:(?i:page)\s*)?[-–—\s]*)([A-Z]{1,2}-)?(\d{1,3})([-–—\s]*)" text))
              (found (re-matches #"()()(\d{1,3})(\s+(?:\D|(?:19|20)\d\d\s+\p{L}).*)" text))
              (found (re-matches #"(.*[^\d\s,.$(].*?\s)([A-Z]{1,2}-)?(\d{1,3})()" text))])))))

(defn- contents-link?
  "True for the link to the table of contents at the top of a page."
  [line]
  (boolean (re-find #"(?i)^\W*(?:table of contents|index)\W*$" (:text line))))

(defn- marked-lines
  "The lines that can be page numbers as {:page :start :end :weight :side}. One
   next to a page break weighs most, then one whose text around the number
   comes back on other pages. :side is :foot before a break, :head after one."
  [lines breaks]
  (let [between? (fn [a b] (some-> (first (subseq breaks > a)) (<= b)))
        candidates (for [i (range (count lines))
                         :let [line (nth lines i)]
                         found (numbers-of (:text line))]
                     (let [near (fn [step]
                                  (first (drop-while contents-link?
                                                     (keep #(get lines %) (take 3 (rest (iterate step i)))))))
                           nxt (near inc)
                           prv (near dec)]
                       (assoc found
                              :start (:start line)
                              :end (:end line)
                              :side (cond
                                      (or (nil? nxt) (between? (dec (:end line)) (:start nxt))) :foot
                                      (and prv (between? (dec (:end prv)) (:start line))) :head))))
        pages-of (update-vals (group-by :frame candidates) #(count (distinct (map :page %))))]
    (map (fn [{:keys [side frame] :as c}]
           (assoc c :weight (+ 1 (if side 10 0) (if (<= 5 (pages-of frame)) 3 0))))
         candidates)))

(defn- best-run
  "The run of page numbers of one kind that counts up through the document
   with the greatest weight, a few numbers missing at most."
  [marks]
  (let [ends (reduce (fn [best {:keys [page weight] :as mark}]
                       (let [n (second page)
                             before (->> (range (- n 3) n)
                                         (keep best)
                                         (sort-by (juxt :total #(second (:page (:mark %)))))
                                         last)
                             total (+ weight (:total before 0))]
                         (if (< total (:total (best n) 0))
                           best
                           (assoc best n {:mark mark :total total :before before}))))
                     {} marks)]
    (when (seq ends)
      (->> (apply max-key :total (vals ends))
           (iterate :before)
           (take-while some?)
           (map :mark)
           reverse
           vec))))

(defn page-map
  "The pages of a document by their printed numbers: a map of [prefix number]
   to {:start :end}, positions of the text of the page without its number.
   Pages without a number belong to the next one that has one; the first one
   begins at the page break before it. {} when there are fewer than five
   numbers. breaks is the sorted set of the positions of the page breaks, end
   the position after the last text."
  [lines breaks end]
  (let [;; not the break between the page and its number
        page-start (fn [i]
                     (let [before (:end (last (take-while #(< (:start %) i) lines)) 0)]
                       (or (first (rsubseq breaks < before)) 0)))
        links (into {} (map (juxt :start :end)) (filter contents-link? lines))
        starts (into (sorted-set) (map :start) lines)
        ;; after the link to the table of contents
        text-start (fn [from to]
                     (let [i (first (subseq starts >= from))]
                       (or (when (and i (< i to)) (links i)) from)))]
    (into {}
          (mapcat
           (fn [[prefix marks]]
             (let [run (best-run marks)
                   head? (< (count (filter #(= :foot (:side %)) run))
                            (count (filter #(= :head (:side %)) run)))]
               (when (<= 5 (count run))
                 (mapcat (fn [before {:keys [page] :as mark} after]
                           (let [n (second page)
                                 [from to] (if head?
                                             [(:end mark) (:start after end)]
                                             [(or (:end before) (page-start (:start mark))) (:start mark)])
                                 span {:start (text-start from to) :end to}]
                             (for [k (range (if before (inc (second (:page before))) n) (inc n))]
                               [[prefix k] span])))
                         (cons nil run)
                         run
                         (concat (rest run) [nil])))))
           (group-by (comp first :page) (marked-lines lines breaks))))))

;;; ---------------------------------------------------------------------------
;;; Page references
;;; ---------------------------------------------------------------------------

(def ^:private page-list
  "Source of the regex of the pages of a reference: \"19-20, 89-92\",
   \"5 through 27\", \"94 and 95\", \"28 through Page 31\"."
  (let [page "(?:[A-Z]{1,2}-)?\\d{1,3}(?![\\d%])"
        range (str page "(?:\\s*(?:[-–—]|to\\b|through\\b|thru\\b|though\\b)\\s*(?:(?i:pages?)\\s+)?" page ")?")]
    (str range "(?:\\s*(?:,\\s*and\\b|,|;|and\\b|&)\\s*(?:(?i:pages?)\\s+)?" range ")*+")))

(def ^:private named-pages
  (re-pattern (str "(?i:\\bpages?\\b|\\bpp?\\.):?\\s+(" page-list ")")))

(def ^:private last-pages
  "Pages at the end of a line, not after another number, except a year:
   \"Consolidated Balance Sheets at December 31, 2007 and 2006 40\", nor after
   what else has a number: \"Refer to Item 10.\" A note may follow: \"304-306*\"."
  (re-pattern (str "(?:^|(?<=[\\s.…]))(?:(?<=\\b(?:19|20)\\d\\d\\s)|(?<![\\d,$]\\s))"
                   "(?<!\\b(?i:items?|notes?|parts?|sections?|tables?|rules?|exhibits?|schedules?|forms?)\\s)"
                   "(" page-list ")\\s*[.;*]*\\s*$")))

(defn- ranges
  "\"19-20, F-3\" -> [[[\"\" 19] [\"\" 20]] [[\"F-\" 3] [\"F-\" 3]]]"
  [s]
  (let [page (fn [[_ prefix n]] [(str prefix) (parse-long n)])]
    (->> (re-seq #"((?:[A-Z]{1,2}-)?\d{1,3})(?:\s*(?:[-–—]|to\b|through\b|thru\b|though\b)\s*(?:(?i:pages?)\s+)?((?:[A-Z]{1,2}-)?\d{1,3}))?" s)
         (mapv (fn [[_ a b]]
                 (let [parse #(page (re-matches #"([A-Z]{1,2}-)?(\d{1,3})" %))]
                   [(parse a) (parse (or b a))]))))))

(def ^:private elsewhere
  "What refers to another document; management's annual report on internal
   control is a part of this one."
  #"(?i)\bannual report\b(?!\s+on\s+internal\b)|\bproxy\b|\bincorporated\b|\bexhibit\s+\d|\bappendix\b")

(def ^:private besides
  "What begins a reference to something that is not the item itself: \"should
   be read in conjunction with the financial statements on pages 118 to 211\"."
  #"(?i)\bin conjunction with\b|\bshould be read\b|\bfor (?:further|additional|more) information\b|\bsee also\b")

(defn named-ranges
  "The page ranges that a text names after the word \"page\", the first time it
   does: \"on pages 18 through 22 of the Annual Report\"."
  [s]
  (some-> (re-find named-pages s) second ranges))

(defn- line-references
  "The page ranges that a line of an index names, nil if none."
  [line]
  (when-let [line (when-not (re-find elsewhere line)
                    (first (str/split line besides 2)))]
    (seq (or (seq (mapcat (comp ranges second) (re-seq named-pages line)))
             (some-> (re-find last-pages line) second ranges)))))

(def ^:private bare-pages
  "A line of nothing but pages."
  (re-pattern (str "(?:(?i:on\\s+)?(?i:pages?)\\s+)?" page-list "\\s*[.;*]*\\s*")))

(defn- entry-lines
  "The lines of text that can belong to the entry of an item in an index: up
   to the next part or item, without the printed number of the page below."
  [text]
  (let [[line & more] (->> (str/split-lines text)
                           (remove str/blank?)
                           (take-while #(not (re-find #"^(?i:part\s+[IVX]+\b|items?\b\W*\d)" %))))]
    (when line
      (cons line (remove #(re-matches #"[-–—\s]*(?:[A-Z]{1,2}-)?\d{1,3}[-–—\s]*" %) more)))))

(defn references
  "The pages that the entry of an item in an index refers to: {:ranges
   :captions :entry}, or nil when the text is no such entry. A range is [first
   last], captions are the quoted headings (See \"Risk Factors\" at pages 21
   through 24), :entry is the part of text that was read. When the entry begins
   with its own pages, the lines after it are about parts of them; else
   (\"Results of operations Pages 18-29\") all lines count, but not those of the
   last? entry, which may have other contents of the filing after it. A text
   that says more than where the item is found is no entry."
  [text last?]
  (let [[line :as lines] (when (< (count text) 5000) (entry-lines text))]
    (when (and line (not (re-find #"(?i)^\W*(?:none|not applicable|n/a)\b" line)))
      (let [own? (or (re-matches bare-pages line)
                     ;; not "Results of operations Pages 18-29"
                     (and (re-find named-pages line)
                          (re-find #"(?i)[“\"]|^(?:see|on|the|at|refer|information)\b" line)))
            entry (if (or last? own?) [line] lines)
            found (mapcat line-references entry)
            others (remove line-references (if (re-matches bare-pages line) entry lines))]
        (when (and (seq found)
                   (or last? (< (reduce + (map count others)) 400)))
          {:ranges (vec (distinct found))
           :captions (mapv second (re-seq #"[“\"]([^“”\"]{4,200}?)[,.:]?[”\"]" (str/join "\n" entry)))
           :entry (str/join "\n" entry)})))))

(defn unnamed-entries
  "The entries of a cross-reference index that does not write \"Item\", as
   Citigroup's: \"7A. Quantitative and Qualitative Disclosures About Market Risk
   64-120, 165-169\". Maps of :part (\"I\", nil before the first), :number,
   :title and what references gives. An entry may go on in the next lines."
  [lines]
  (let [texts (->> (map :text lines)
                   (drop-while #(not (re-find #"(?i)^\W*form 10-[KQ] cross.?reference index\W*$" %)))
                   rest
                   (take 120))
        rows (reduce (fn [rows text]
                       (if (str/ends-with? (or (peek rows) "") ",")
                         (conj (pop rows) (str (peek rows) " " text))
                         (conj rows text)))
                     [] texts)]
    (:out
     (reduce (fn [{:keys [part] :as acc} row]
               (if-let [[_ part] (re-find #"^(?i:part)\s+([IVX]+)\b" row)]
                 (assoc acc :part part)
                 (let [[_ number entry] (re-find #"^(\d{1,2}[A-C]?)\.\s+(.*)" row)
                       found (when number (line-references entry))]
                   (cond-> acc
                     found (update :out conj {:part part
                                              :number number
                                              :title (str/trim (str/replace entry (re-pattern (str "\\s*" page-list "\\s*[.;*]*\\s*$")) ""))
                                              :ranges (vec found)
                                              :captions []
                                              :entry entry})))))
             {:part nil :out []}
             rows))))

(defn- page<= [[prefix-a a] [prefix-b b]] (and (= prefix-a prefix-b) (<= a b)))

(defn merge-ranges
  "Page ranges in the order of the document, those that overlap or follow each
   other as one. Ranges that run backwards are left out."
  [ranges]
  (reduce (fn [out [[prefix n :as from] to]]
            (let [[last-from last-to] (peek out)]
              (if (and last-to (page<= [prefix (dec n)] last-to))
                (conj (pop out) [last-from (if (page<= to last-to) last-to to)])
                (conj out [from to]))))
          []
          (sort (filter (partial apply page<=) ranges))))

(defn format-ranges
  "[[[\"\" 19] [\"\" 20]] [[\"F-\" 3] [\"F-\" 3]]] -> \"19-20, F-3\""
  [ranges]
  (str/join ", " (map (fn [[a b]] (if (= a b) (apply str a) (str (apply str a) "-" (apply str b)))) ranges)))

;;; ---------------------------------------------------------------------------
;;; Headings on a page
;;; ---------------------------------------------------------------------------

(defn- letters
  "The letters of s without an item number before them, in lower case."
  [s]
  (-> (str s)
      (str/replace #"(?i)^\s*items?\s+\d+[A-C]?\b" "")
      (str/replace #"[^\p{L}]+" "")
      str/lower-case))

(defn- lines-within [lines {:keys [start end]}]
  (filter #(and (<= start (:start %)) (< (:start %) end)) lines))

(defn- heading-text
  "What can be a heading in a line: all of a short one, or the capitals that
   begin a paragraph: \"RISK FACTORS. The following discussion ...\"."
  [text]
  (or (second (re-find #"^(\p{Lu}[^\p{Ll}]{3,150}?)[.:]\s+\p{Lu}\p{L}*\s\p{Ll}" text))
      (when (< (count text) 250) text)))

(defn heading-position
  "The position of the first line within span that is one of the captions, or
   begins with it in capitals (see heading-text), or nil. Of two long ones, one
   may be the beginning of the other (\"Management's Discussion and Analysis\").
   Lines that end in a number are entries of a table of contents."
  [lines span captions]
  (let [captions (remove str/blank? (map letters captions))
        same? (fn [line]
                (some #(or (= line %)
                           (and (<= 12 (min (count line) (count %)))
                                (or (str/starts-with? line %) (str/starts-with? % line))))
                      captions))]
    (some (fn [{:keys [text] :as line}]
            (when-let [heading (heading-text text)]
              (when (and (not (re-find #"\d\s*$" heading))
                         (same? (letters heading)))
                (:start line))))
          (lines-within lines span))))

(defn names?
  "True when a short line within span has one of the phrases in it, whatever
   else it says: \"Table 1: Selected Financial Data\"."
  [lines span phrases]
  (let [phrases (map letters phrases)]
    (boolean (some (fn [{:keys [text]}]
                     (when (< (count text) 120)
                       (let [line (letters text)]
                         (some #(str/includes? line %) phrases))))
                   (lines-within lines span)))))
