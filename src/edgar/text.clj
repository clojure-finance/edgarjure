(ns edgar.text
  "Internal: the readable text of filings, parsed HTML (hickory trees) or
   plain text, used by edgar.filing, edgar.extract and edgar.tables. Not part
   of the public API.

   Paragraphs and other block elements are set off by a blank line, <br> and
   table rows by a line break, table cells by a space. White space in the
   source counts as a single space, except in <pre>. Inline elements add
   nothing, so \"<font>O</font>ur\" is \"Our\"."
  (:require [clojure.string :as str]
            [hickory.core :as hickory])
  (:import [org.jsoup.nodes Element Node]
           [org.jsoup.select NodeTraversor NodeVisitor]))

;;; ---------------------------------------------------------------------------
;;; Characters
;;; ---------------------------------------------------------------------------

(def ^:private windows-1252
  "The Windows-1252 characters of the codes 0x80 to 0x9F. The five codes
   without one stay as they are."
  (mapv (fn [code decoded] (if (= \uFFFD decoded) (char code) decoded))
        (range 0x80 0xA0)
        (String. (byte-array (map unchecked-byte (range 0x80 0xA0))) "windows-1252")))

(defn decode-c1
  "Replaces the control characters U+0080 to U+009F by the Windows-1252
   characters they stand for in filings (U+0092 is an apostrophe). The HTML
   parser does this for references such as &#146;, not for raw characters."
  [s]
  (if (re-find #"[\u0080-\u009F]" s)
    (str/replace s #"[\u0080-\u009F]" #(str (windows-1252 (- (int (first %)) 0x80))))
    s))

(defn node-text
  "All text of a hickory node as it is in the source, with ordinary spaces for
   non-breaking ones, without comments; html-text gives it laid out for
   reading."
  [node]
  (cond
    (string? node) (str/replace node "\u00A0" " ")
    (= :comment (:type node)) ""
    (map? node) (str/join (map node-text (:content node)))
    :else ""))

;;; ---------------------------------------------------------------------------
;;; Plain text
;;; ---------------------------------------------------------------------------

(def ^:private xml-start #"^\uFEFF?\s*<\?xml\b")

(def ^:private html-tag
  "A tag that HTML has and a plain-text filing with its SGML tags has not."
  #"(?i)<(?:p|div|br|font|span|td|tr|b)(?:\s[^<>]*)?/?>")

(defn html-content?
  "True when the string looks like HTML: it has a doctype, <html> or <body>
   tag, or, as a part of a page without them, several tags such as <p>, <div>
   or <td>. A bare <table> is not enough — pre-2001 SGML plain-text filings
   mark their tables with <TABLE> too — nor are a few <B> tags in such a
   filing. XML, like that of forms 3, 4 and 5, is no HTML."
  [s]
  (boolean (and s
                (or (re-find #"(?i)<(?:!DOCTYPE\s+html|html|body)\b" s)
                    (and (not (re-find xml-start s))
                         (= 5 (bounded-count 5 (re-seq html-tag s))))))))

(defn plain-content?
  "True when the string is a plain-text filing: neither HTML, not even a part
   of a page without the <html> tag, nor XML like that of forms 3, 4 and 5."
  [s]
  (not (or (html-content? s)
           (re-find xml-start s)
           (re-find html-tag s))))

(defn preformatted
  "The plain text of an HTML page that is nothing but a plain-text filing in
   <pre>, as some filers sent them in the 2000s, else nil: without the tags
   of HTML, which may also mark a heading as bold, and with the characters
   that its references (&amp;) stand for. The SGML tags of plain-text filings
   stay."
  [s]
  (when (and (re-find #"(?i)<pre\b" s)
             (not (re-find #"(?i)<(?:(?:p|div|font|span|td|tr)(?:\s[^<>]*)?/?>|table\s)" s)))
    (-> s
        (str/replace #"(?is)<head\b.*?</head>|<!--.*?-->" "")
        (str/replace #"(?i)</?(?:html|body|pre|b|i|u|a|strong|em|br|hr|center)(?:\s[^<>]*)?/?>" "")
        (org.jsoup.parser.Parser/unescapeEntities false))))

(def ^:private sgml-tag
  "The tags of plain-text filings: pages, tables with their columns and
   notes, and the parts of a submission."
  "</?(?:PAGE|TABLE|CAPTION|S|C|FN|F\\d{1,2}|TEXT|DOCUMENT|TYPE|SEQUENCE|FILENAME|DESCRIPTION|SEC-HEADER|SEC-DOCUMENT|IMS-HEADER|IMS-DOCUMENT)>")

(defn plain-text
  "The text of a plain-text filing without its SGML tags. Lines stay as they
   are; those with nothing but tags are left out."
  [s]
  (-> s
      decode-c1
      (str/replace #"\r\n?" "\n")
      (str/replace (re-pattern (str "(?im)^[ \\t]*(?:" sgml-tag "[ \\t]*)++(?:\\n|\\z)")) "")
      (str/replace (re-pattern (str "(?i)" sgml-tag)) "")))

(defn- sgml-tables
  "The [start end] positions of the <TABLE> ... </TABLE> blocks of a
   plain-text filing. A tag without its counterpart does not count."
  [s]
  (let [m (re-matcher #"(?i)<(/?)TABLE>" s)]
    (loop [start nil, out []]
      (cond
        (not (.find m)) out
        (= "" (.group m 1)) (recur (.start m) out)
        start (recur nil (conj out [start (.end m)]))
        :else (recur nil out)))))

(defn remove-sgml-tables
  "Leaves out the <TABLE> ... </TABLE> blocks of a plain text."
  [s]
  (let [spans (sgml-tables s)]
    (if (empty? spans)
      s
      (str/join (map (fn [[_ from] [to _]] (subs s from to))
                     (cons [0 0] spans)
                     (concat spans [[(count s) nil]]))))))

;;; Page breaks of a plain text
;;;
;;; A page ends in "<PAGE>" on a line of its own, mostly below the page number
;;; ("<PAGE>   2" has a number on the same line), and a paragraph that runs
;;; over the page is in two halves, with the number and the page header
;;; between them. Next to the tag a bare number is sure to be a page number,
;;; so it goes with the tag.

(def ^:private page-tag-line #"(?i)[ \t]*<PAGE>[ \t]*((?:[A-Z]{1,3}-)?\d{0,3})[ \t]*")

(def ^:private page-number-line
  #"(?i)\s*(?:page\s*)?[-–—\s]*(?:[A-Z]{1,3}\s?[-–—]\s?)?\d{1,3}(?:\s+of\s+\d{1,3})?[-–—\s]*")

(defn- stops-within?
  "True for a line of prose that stops within a sentence: a long line with
   several words in lower case, no title."
  [line]
  (boolean (and (re-find #"\S.{45,}[a-z,]\s*$" line)
                (< 4 (count (re-seq #"(?<![\w'’])[a-z]{2,}" line))))))

(defn- goes-on?
  "True for a line that begins within a sentence, with a lower-case word."
  [line]
  (boolean (re-find #"^\s*(?!page\s+\S+\s*$)(?:a\s|[a-z][a-z-]+(?:[\s,.;:)']|$))" line)))

(defn plain-pages
  "A plain text without its <PAGE> lines and the page numbers: a number on
   the <PAGE> line and one alone on the line above it (\"2\", \"- 2 -\",
   \"F-3\", \"Page 2 of 30\"). A paragraph that runs over a page is in one
   piece again: the page header that stood in the middle of it (up to four
   short lines) follows it. Nothing else is left out."
  [s]
  (if-not (re-find #"(?i)<PAGE>" s)
    s
    (let [lines (str/split s #"\n" -1)
          n (count lines)
          blank? #(str/blank? (nth lines %))
          tag #(re-matches page-tag-line (nth lines %))
          ;; the lines at the top of a page that stand before the rest of a
          ;; sentence, as the index of that rest, or nil
          rest-at (fn [i]
                    (loop [j i, headers 0]
                      (cond
                        (or (>= j n) (tag j)) nil
                        (blank? j) (recur (inc j) headers)
                        (goes-on? (nth lines j)) j
                        (and (< headers 4)
                             (<= (count (str/trim (nth lines j))) 80)
                             (not (stops-within? (nth lines j)))) (recur (inc j) (inc headers))
                        :else nil)))
          trimmed (fn [out] (loop [out out] (if (and (seq out) (str/blank? (peek out))) (recur (pop out)) out)))
          ;; what stood within a paragraph follows it, as a paragraph
          flush (fn [out moved] (if (seq moved) (-> (trimmed out) (conj "") (into moved) (conj "")) out))]
      ;; moved: the lines to put after the paragraph that is going on;
      ;; gap?: a blank line more would be one that stood around a <PAGE>
      (loop [i 0, out [], moved [], gap? false]
        (cond
          (>= i n) (str/join "\n" (flush out moved))

          (tag i)
          (let [above (trimmed out)
                above-number? (and (seq above) (re-matches page-number-line (peek above)))
                text (if above-number? (trimmed (pop above)) above)
                j (rest-at (inc i))]
            (if (and j (seq text) (stops-within? (peek text)))
              (recur (long j) text (into moved (remove str/blank?) (subvec lines (inc i) j)) false)
              ;; one blank line where the number or blank lines stood
              (recur (inc i)
                     (cond
                       (not above-number?) (flush out moved)
                       (seq moved) (flush text moved)
                       (seq text) (conj text "")
                       :else text)
                     [] true)))

          (blank? i) (if (and (empty? moved) gap? (seq out) (str/blank? (peek out)))
                       (recur (inc i) out [] true)
                       (recur (inc i) (if (seq moved) (flush out moved) (conj out (nth lines i))) [] (boolean (seq moved))))
          :else (recur (inc i) (conj out (nth lines i)) moved false))))))

(defn plain-body
  "A part of a plain-text filing as text: without its SGML tags and page
   numbers, with the paragraphs that run over a page in one piece (see
   plain-pages)."
  [s]
  (-> s plain-pages plain-text str/trim))

;;; ---------------------------------------------------------------------------
;;; Breaks between texts: 0 none, 1 space, 2 line break, 3 blank line
;;; ---------------------------------------------------------------------------

(def separators
  "The text of a break, by its number."
  ["" " " "\n" "\n\n"])

(def ^:private block-tags
  #{:address :article :aside :blockquote :body :caption :center :dd :div :dl
    :dt :fieldset :figure :footer :form :h1 :h2 :h3 :h4 :h5 :h6 :header :hr
    :li :main :nav :ol :p :pre :section :table :title :ul})

;;; ---------------------------------------------------------------------------
;;; Parsing
;;;
;;; The functions that read a tree call themselves once per level, so a tree
;;; of a thousand levels overflows the stack. Filings get that deep by tags
;;; that are never closed: each "<PAGE>" of a filing with 1,400 pages is then
;;; inside the one before it.
;;; ---------------------------------------------------------------------------

(def ^:private deep-level
  "Below this level, inline elements are taken out of a tree. Of 400 sampled
   10-Ks in HTML, none has more than 83 levels once its <page> elements are
   empty."
  100)

(def ^:private deepest-level
  "A tree with more levels than this is not read: its other elements are
   nested too deeply for a thread's stack."
  250)

(def ^:private structure-tags
  "Elements that are not inline: without them the text or its tables change."
  (into block-tags [:br :html :head :script :style :tbody :td :tfoot :th :thead :tr]))

(defn- levels
  "{:depth :deep} of a jsoup tree: the number of its levels, and its elements
   below deep-level."
  [^Node root]
  (let [depth (volatile! 0)
        deep (java.util.ArrayList.)]
    (NodeTraversor/traverse
     (reify NodeVisitor
       (head [_ node level]
         (when (< (long @depth) level) (vreset! depth level))
         (when (and (< (long deep-level) level) (instance? Element node)) (.add deep node)))
       (tail [_ _ _]))
     root)
    {:depth @depth :deep (vec deep)}))

(defn parse-html
  "The hickory tree of an HTML document. A <page> element is left empty, with
   its content behind it, and inline elements nested more than deep-level
   deep give way to their content: neither changes the text. Throws ex-info
   with :type ::nested-too-deeply for a document that is still too deep to
   read."
  [^String html]
  (let [doc (hickory/parse html)]
    (doseq [^Element page (.select doc "page")]
      (.before page (Element. "page"))
      (.unwrap page))
    (let [{:keys [depth deep]} (levels doc)]
      (when (< (long deep-level) (long depth))
        (doseq [^Element element deep
                :when (not (structure-tags (keyword (.normalName element))))]
          (.unwrap element))
        (let [depth (:depth (levels doc))]
          (when (< (long deepest-level) (long depth))
            (throw (ex-info (str "HTML nested too deeply to read: " depth " levels")
                            {:type ::nested-too-deeply :depth depth}))))))
    (hickory/as-hickory doc)))

(defn- inline-style?
  "True for an element set as inline by its style attribute; some filing
   software writes <div style=\"display:inline\"> within a sentence."
  [node]
  (boolean (some->> node :attrs :style (re-find #"(?i)\bdisplay\s*:\s*inline\s*(?:[;!]|$)"))))

(def ^:private prose-length
  "From this many non-blank characters on, a table cell holds prose, whose
   paragraphs are kept; a shorter one is a single line."
  200)

(defn- collapse
  "s with every run of white space, non-breaking spaces included, as one
   space. A loop, since it runs on every text of a filing."
  ^String [^String s]
  (let [sb (StringBuilder. (.length s))]
    (loop [i 0, in-space? false]
      (if (< i (.length s))
        (let [c (.charAt s i)
              blank? (or (Character/isWhitespace c) (= \u00A0 c))]
          (when-not (and blank? in-space?)
            (.append sb (if blank? \space c)))
          (recur (inc i) blank?))
        (.toString sb)))))

(defn- non-blank-count
  "The number of characters of s that are not white space."
  ^long [^String s]
  (loop [i 0, n 0]
    (if (< i (.length s))
      (let [c (.charAt s i)]
        (recur (inc i) (if (or (Character/isWhitespace c) (= \u00A0 c)) n (inc n))))
      n)))

(defn- cell-kind
  "What a table cell holds: :layout (another table), :prose or :short. The
   scan ends at the first nested table, so nested cells are not read twice."
  [cell]
  (let [size (reduce (fn walk [n node]
                       (cond
                         (string? node) (if (< n prose-length)
                                          (+ n (non-blank-count node))
                                          n)
                         (= :table (:tag node)) (reduced :layout)
                         (= :element (:type node)) (let [r (reduce walk n (:content node))]
                                                     (if (= :layout r) (reduced r) r))
                         :else n))
                     0 (:content cell))]
    (cond
      (= :layout size) :layout
      (>= size prose-length) :prose
      :else :short)))

(def ^:private cell-tags #{:td :th})

(defn- break-around
  "The break before and after an element, nil for inline ones. A table row
   with prose in it is a paragraph, not a line."
  [{:keys [tag content] :as node}]
  (cond
    (= :tr tag) (if (every? #(= :short (cell-kind %)) (filter #(cell-tags (:tag %)) content)) 2 3)
    (= :table tag) 3
    (block-tags tag) (when-not (inline-style? node) 3)))

(defn- digit? [c] (and c (Character/isDigit ^char c)))

(defn- word-char? [c] (and c (Character/isLetterOrDigit ^char c)))

(defn- number-mark?
  "True when a raised or lowered number must not be joined to the text next
   to it, as in \"9<sup>5</sup>/<sub>8</sub>%\" (not 95/8) and
   \"liabilities<sup>1</sup>\". mark and last-mark are the <sup> or <sub>
   elements around the text that starts with c and around the one before it,
   which ends with last-char. A lowered number stays on a letter: \"CO2\"."
  [mark c last-mark last-char]
  (and (not (identical? mark last-mark))
       (word-char? last-char)
       (word-char? c)
       (or (and (digit? c)
                (case (:tag mark) :sup true, :sub (digit? last-char), false))
           (and (= :sup (:tag last-mark)) (digit? last-char)))))

(defn- list-mark?
  "True for a text that is only the mark of a list entry or a note, such as
   a bullet, \"(1)\" or \"a.\", when the text that starts with c can follow
   it. The space between the two is often only a matter of style."
  [text c]
  (boolean (or (re-matches #"[•·▪◦●○■□‣∙§*†‡]|\((?:\d{1,3}|[A-Za-z]|[ivxIVX]+)\)|(?:\d{1,3}|[a-z])\)" text)
               (and (not (digit? c))
                    (re-matches #"[-–—]|(?:\d{1,3}|[A-Za-z]|[ivxIVX]+)\." text)))))

(defn prose-row?
  "True for a table row that holds sentences, given the texts of its cells: a
   paragraph of a page that is laid out as a table, or an entry of a list. A
   row with figures, or with a number before its text as in a list of
   exhibits, is none."
  [cells]
  (let [cells (->> cells
                   (map str/trim)
                   (remove str/blank?)
                   (remove #(list-mark? % \A)))
        sentence? (fn [s]
                    (and (< 4 (count (re-seq #"(?<=\s)\p{Ll}{2,}" s)))
                         (< (* 5 (count (re-seq #"\d" s))) (count s))
                         (or (<= prose-length (non-blank-count s))
                             (and (= 1 (count cells))
                                  (re-find #"[.;!?][\"”’)]*$" s)))))]
    (boolean (and (some sentence? cells)
                  (not-any? #(re-matches #"[\s*†+$(]*[\d,.]+(?:\([A-Za-z\d]+\))*[\s*†+%)a-z]*|[-–—$\s]+" %) cells)))))

(defn- fraction-start?
  "True for a text that starts with a proper fraction such as 7/8, but not
   with a date."
  [text]
  (when-let [[_ n d] (re-find #"^(\d{1,2})\s?[/\u2044]\s?(2|3|4|5|8|16|32|64)(?![\d/])" text)]
    (< (parse-long n) (parse-long d))))

(defn- separate-fractions
  "Sets a space between a whole number and a fraction of its own element,
   \"33<font size=1>1/3</font>%\", which may be in several pieces."
  [pieces]
  (let [strings (filterv pieces (range (count pieces)))
        text-at #(second (pieces (strings %)))]
    (reduce (fn [out k]
              (let [[break text] (pieces (strings k))]
                (if (and (zero? break)
                         (digit? (first text))
                         (digit? (last (text-at (dec k))))
                         (->> (range (inc k) (min (+ k 4) (count strings)))
                              (map #(pieces (strings %)))
                              (take-while (comp zero? first))
                              (map second)
                              (apply str text)
                              fraction-start?))
                  (assoc out (strings k) [1 text])
                  out)))
            pieces
            (range 1 (count strings)))))

;;; ---------------------------------------------------------------------------
;;; Text of a tree
;;; ---------------------------------------------------------------------------

(defn pieces
  "The text of a hickory tree in pieces: a vector with one entry per node, in
   document order (each node before its content). The entry of a string is
   [break text], with the break (0 to 3) between it and the text before it;
   those of elements, blank strings, comments, scripts and styles are nil.
   A part of the document is a subvec of it; see join-pieces."
  [tree]
  (let [out (java.util.ArrayList.)
        pending (volatile! 0)       ; break since the last text
        brs (volatile! 0)           ; <br> since the last text
        texts (volatile! 0)         ; number of texts so far
        last-char (volatile! nil)
        last-mark (volatile! nil)
        opening (volatile! nil)     ; the last text, if it begins a paragraph or cell
        ;; Inside a short cell, and before the first text of any cell without
        ;; a table, a break is only a space: the row stays in one line.
        raise (fn [level {:keys [cell cell-start]}]
                (vswap! pending max (if (or (= :short cell)
                                            (and (= :prose cell) (= @texts cell-start)))
                                      (min 1 level)
                                      level)))
        add (fn [text {:keys [mark cell-start]} trailing-space?]
              (let [c (first text)
                    break (if (and (zero? @pending)
                                   (or (number-mark? mark c @last-mark @last-char)
                                       (some-> @opening (list-mark? c))))
                            1
                            @pending)]
                (.add out [break text])
                (vreset! opening (when (or (< 1 break) (zero? @texts) (= @texts cell-start)) text))
                (vreset! pending (if trailing-space? 1 0))
                (vreset! brs 0)
                (vswap! texts inc)
                (vreset! last-char (last text))
                (vreset! last-mark mark)))
        add-string (fn [s {:keys [pre? hidden?] :as ctx}]
                     (cond
                       hidden? (.add out nil)

                       pre?
                       (let [s (cond-> (-> (decode-c1 s)
                                           (str/replace "\u00A0" " ")
                                           (str/replace #"\r\n?" "\n"))
                                 (< 1 @pending) (str/replace #"^(?:[^\S\n]*\n)+" ""))]
                         (if (or (= "" s) (and (< 1 @pending) (str/blank? s)))
                           (.add out nil)
                           (add s ctx false)))

                       :else
                       (let [t (collapse s)]
                         (when (str/starts-with? t " ") (raise 1 ctx))
                         (if (or (= "" t) (= " " t))
                           (.add out nil)
                           (add (decode-c1 (str/trim t)) ctx (str/ends-with? t " "))))))]
    (letfn [(walk-cell [node ctx]
              (let [kind (cell-kind node)
                    before @pending
                    start @texts]
                (raise 1 ctx)
                (run! #(walk % (assoc ctx :cell kind :cell-start start)) (:content node))
                (cond
                  (= :layout kind) (raise 1 ctx)
                  (= start @texts) (vreset! pending (max 1 before))
                  :else (vreset! pending 1))
                (vreset! brs 0)))
            (walk [node ctx]
              (if (string? node)
                (add-string node ctx)
                (let [{:keys [tag type content]} node]
                  (.add out nil)
                  (cond
                    (= :br tag) (raise (if (< 1 (vswap! brs inc)) 3 2) ctx)
                    (cell-tags tag) (walk-cell node ctx)
                    :else
                    (let [break (break-around node)
                          ctx (cond-> ctx
                                (or (= :comment type) (#{:script :style} tag)) (assoc :hidden? true)
                                (= :pre tag) (assoc :pre? (not= :short (:cell ctx)))
                                (= :table tag) (assoc :pre? false)
                                (#{:sup :sub} tag) (assoc :mark node))]
                      (when break (raise break ctx))
                      (run! #(walk % ctx) content)
                      (when break (raise break ctx)))))))]
      (walk tree {}))
    (separate-fractions (vec out))))

;;; ---------------------------------------------------------------------------
;;; Sentences that run over a page break
;;;
;;; Filings imitate printed pages: a sentence that runs over a page is two
;;; paragraphs, with the page number and often a "Table of Contents" link and
;;; the page header between them.
;;; ---------------------------------------------------------------------------

(defn- unfinished?
  "True for a paragraph of prose that stops within a sentence. One that ends
   in \"; and\" is an entry of a list, one of several lines that ends in a
   figure a table."
  [^String p]
  (boolean (and (>= (count p) 80)
                (let [c (.charAt p (dec (count p)))]
                  (or (Character/isLowerCase c)
                      (= \, c)
                      (and (Character/isDigit c) (not (str/includes? p "\n")))))
                (not (re-find #";\s*(?:and|or)$" (subs p (- (count p) 10)))))))

(defn- continuation?
  "True for a paragraph that begins within a sentence: with a lower-case
   word, not the mark of a list entry (\"a.\", \"o\"), a name (\"iPhone\") or
   \"page 21\"."
  [p]
  (boolean (re-find #"^(?!page\s+\S+$)(?:a\s|[a-z][a-z-]+(?:[\s,.;:)’']|$))" p)))

(defn- page-number?
  "True for a paragraph that is a page number (\"21\", \"F-3\", \"- 21 -\",
   \"Page 21\") or a page footer that ends in one (\"Apple Inc. | 2026 Form
   10-K | 25\")."
  [p]
  (boolean (or (re-matches #"(?i)(?:page\s*)?[-–—\s]*(?:[A-Z]{1,3}\s?[-–—]\s?)?\d{1,3}[-–—\s]*" p)
               (re-find #"(?i)(?:\||\bpage)\s*(?:[A-Z]{1,3}-)?\d{1,3}$" p)
               (re-find #"(?i)^\d{1,3}\s.*\bform 10-[KQ]\b|\bform 10-[KQ]\b.*\s\d{1,3}$" p))))

(defn- page-mark?
  "True for a paragraph that shows a page break: a page number, a page footer
   that ends in one (see page-number?) or a link to the contents."
  [p]
  (boolean (or (page-number? p)
               (re-find #"(?i)\btable of contents\b" p))))

(defn- stops-short?
  "True for a paragraph that ends in a word that ends no sentence: \"of the\"."
  [p]
  (boolean (re-find #"\s(?:the|an?|of|and|or|to|for|with|in|on|at|by|from|as|into|than|that|which|under|between|our|its|their|this|these|is|are|was|were|be|been|has|have|had|will|may|not)$"
                    ;; only the end: a paragraph put together from many can be long
                    (subs p (max 0 (- (count p) 10))))))

(defn- prose?
  "True for a paragraph in sentences, one that can go on with a name or an
   amount: no title, table row or list entry."
  [p]
  (boolean (and (>= (count p) 60)
                (not (str/includes? p "\n"))
                (re-find #"^[A-Z0-9$“\"]" p)
                (not (re-find #"^(?:\w{1,3}[.)]\s|\d+\.\d+\s+[A-Z]|(?i:item|part|note)\s+[\dIVX]|The accompanying notes\b)" p))
                (< 5 (count (re-seq #"(?<=\s)[a-z]{2,}" p))))))

(defn- page-break
  "The number of paragraphs at the start of ps that stand between p, which
   stops within a sentence, and the rest of the sentence: a few short ones, a
   page mark among them, or none when some filing software made a paragraph
   of every page or line. nil if the rest is not found. It begins in lower
   case, or with a name or an amount after a word such as \"the\"."
  [p ps]
  (let [goes-on? (if (stops-short? p) (some-fn continuation? prose?) continuation?)
        between (take-while #(and (<= (count %) 120) (not (goes-on? %))) (take 8 ps))
        n (count between)]
    (when (and (if (zero? n)
                 (Character/isLowerCase ^char (last p))
                 (some page-mark? between))
               (some-> (first (drop n ps)) goes-on?))
      n)))

(def ^:private abbreviations
  #{"approx" "art" "co" "corp" "dr" "etc" "fig" "inc" "jr" "ltd" "mr" "mrs"
    "ms" "no" "nos" "sec" "sr" "st" "vs"})

(defn- split-sentence
  "[sentence rest] of a paragraph, rest nil when there is no second sentence.
   Doubtful ends, after an abbreviation or initial, do not count."
  [p]
  (let [m (re-matcher #"(\S*)[.!?][”\"’')\]]*(\s+)(?=[“\"‘(]?[A-Z0-9•])" p)]
    (loop []
      (cond
        (not (.find m)) [p nil]
        (let [word (str/replace (.group m 1) #"^[^\p{L}\d]+" "")]
          (or (re-matches #"\p{L}|.*\..*\p{L}.*|\p{L}.*\..*" word)
              (abbreviations (str/lower-case word)))) (recur)
        :else [(subs p 0 (.start m 2)) (subs p (.end m 2))]))))

(defn- rejoin-pages
  "text with the sentences that run over a page break in one piece. What was
   between the two halves follows the sentence; when nothing was, the two
   paragraphs are one."
  [text]
  (loop [out [], moved [], [p & more] (str/split text #"\n\n" -1)]
    (if (nil? p)
      (str/join "\n\n" out)
      (if-let [n (when (unfinished? p) (page-break p more))]
        (let [[sentence others] (if (and (zero? n) (empty? moved))
                                  [(nth more n) nil]
                                  (split-sentence (nth more n)))
              whole (str p " " sentence)
              moved (into moved (take n more))
              later (drop (inc n) more)]
          (if others
            (recur (-> out (conj whole) (into moved)) [] (cons others later))
            (recur out moved (cons whole later))))
        (recur (-> out (conj p) (into moved)) [] more)))))

(defn- without-page-tags
  "text without the paragraphs that are a \"<PAGE>\" tag, as the HTML made
   from a plain-text filing has them, and without the page number in the
   paragraph above each (as plain-pages does for plain text)."
  [text]
  (if-not (re-find #"(?i)<PAGE>" text)
    text
    (->> (str/split text #"\n\n" -1)
         (reduce (fn [out p]
                   (cond
                     (not (re-matches page-tag-line p)) (conj out p)
                     (and (seq out) (re-matches page-number-line (peek out))) (pop out)
                     :else out))
                 [])
         (str/join "\n\n"))))

;;; ---------------------------------------------------------------------------
;;; Running page headers
;;;
;;; What a filing repeats at the top or bottom of every page, next to the page
;;; number: a link to the contents, the name of the company, "Part II", the
;;; title of the item with "(continued)". A title of the text itself can stand
;;; next to a page number too, and can be repeated ("Net sales" for every
;;; segment), so a header is what is repeated at the page breaks and hardly
;;; anywhere else.
;;; ---------------------------------------------------------------------------

(def ^:private header-length
  "A paragraph at a page break is no longer than this."
  120)

(defn- contents-link?
  "True for a paragraph that is a link to the table of contents and no more."
  [p]
  (boolean (re-matches #"(?i)\W*(?:table\s+of\s+contents|(?:back|return)\s+to\s+(?:the\s+)?(?:table\s+of\s+)?(?:contents|index|top))\W*" p)))

(defn- header-key
  "What two page headers have in common: the text of a short paragraph with a
   letter, whatever the number at its start or end (the page), or nil. A
   page number or a link to the contents has none."
  [p]
  (when (and (<= (count p) (long header-length))
             (re-find #"\p{L}" p)
             (not (page-number? p))
             (not (contents-link? p)))
    (-> p (str/replace #"^\d+|\d+$" "0") (str/replace #"\s+" " "))))

(defn- at-page-break
  "The positions of the paragraphs at a page break: a page number or a link
   to the contents, and the headers (keys, see header-key) in a row before
   and behind it."
  [paragraphs headers]
  (let [mark? (fn [p] (and (<= (count p) (long header-length))
                           (or (page-number? p) (contents-link? p))))
        part? (fn [i] (when-let [p (get paragraphs i)]
                        (or (mark? p) (some-> (header-key p) headers))))]
    (into #{}
          (mapcat (fn [i]
                    (when (mark? (nth paragraphs i))
                      (concat [i]
                              (take-while part? (iterate dec (dec (long i))))
                              (take-while part? (iterate inc (inc (long i))))))))
          (range (count paragraphs)))))

(defn- pieces-text
  "The text of consecutive pieces as it stands in the document."
  [ps]
  (let [sb (StringBuilder.)]
    (doseq [[break ^String text] ps :when text]
      (when (< 1 (long break))
        (while (and (pos? (.length sb))
                    (Character/isWhitespace (.charAt sb (dec (.length sb)))))
          (.setLength sb (dec (.length sb)))))
      (when (pos? (.length sb))
        (.append sb ^String (separators break)))
      (.append sb text))
    (str/trim (str sb))))

(defn running-headers
  "The page headers and footers of a document, given all its pieces: the
   keys (see header-key) of the paragraphs that stand at a page break four
   times out of five, and at three page breaks or more: at one page break in
   twenty when the document has more than sixty, unless the header ends in
   \"(continued)\". Without that, a title that happens to stand at the top
   of three of a hundred pages would be one. A paragraph is at a page break
   when it is next to the page number, to a link to the contents or to
   another header that is."
  [ps]
  (let [paragraphs (str/split (pieces-text ps) #"\n\n")
        ks (mapv header-key paragraphs)
        total (frequencies (remove nil? ks))
        short (filter #(<= (count %) (long header-length)) paragraphs)
        pages (max (count (filter page-number? short)) (count (filter contents-link? short)))
        enough (fn [k] (if (re-find #"(?i)\bcontinued\W*$" k) 3 (max 3 (quot pages 20))))]
    (loop [headers #{}, rounds 0]
      (let [at (at-page-break paragraphs headers)
            beside (frequencies (for [i (range (count ks))
                                      :let [k (nth ks i)]
                                      :when (and k (or (at i) (at (dec (long i))) (at (inc (long i)))))]
                                  k))
            found (into #{}
                        (keep (fn [[k n]]
                                (when (and (<= (long (enough k)) (long n))
                                           (<= (* 4 (long (total k))) (* 5 (long n))))
                                  k)))
                        beside)]
        (if (or (= found headers) (= 8 rounds))
          found
          (recur found (inc rounds)))))))

(defn- without-headers
  "text without the links to the contents and the page headers (see
   running-headers) at its page breaks. The page numbers stay."
  [text headers]
  (let [paragraphs (str/split text #"\n\n" -1)
        at (at-page-break paragraphs headers)]
    (->> paragraphs
         (keep-indexed (fn [i p] (when-not (and (at i) (not (page-number? p))) p)))
         (str/join "\n\n"))))

(defn join-pieces
  "The text of consecutive pieces. Sentences that run over a page break are
   put together again, and \"<PAGE>\" tags left out with their page numbers.
   With headers, the running-headers of the document, the text is without
   them and without its links to the contents."
  ([ps] (join-pieces ps nil))
  ([ps headers]
   (cond-> (rejoin-pages (pieces-text ps))
     headers (without-headers headers)
     true without-page-tags)))

(defn html-text
  "The text of a hickory tree."
  [tree]
  (join-pieces (pieces tree)))
