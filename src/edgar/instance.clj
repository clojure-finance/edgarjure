(ns edgar.instance
  "The facts of one filing, read from its XBRL instance document.

   The company-facts endpoint behind edgar.xbrl has one value per concept and
   period, and only for the tags of the standard taxonomies. A filing says
   more: the same concept broken down along an axis (revenue by segment,
   product or country, debt by instrument), the tags a company defines for
   itself, the data of the cover page, and whole tables that are tagged only
   there, such as pay versus performance in a proxy statement. All of that is
   in the instance document, which every XBRL filing has: a file of its own
   until about 2019 (EX-101.INS), since then the one the SEC extracts from
   the inline-XBRL document (*_htm.xml).

   An instance has three kinds of entries: contexts (a period, and the
   members of the axes a value belongs to), units and facts, each fact
   pointing to its context and unit. parse reads them in one pass with a
   streaming parser, since the instance of a large bank has 15 MB;
   filing-facts gives the facts of a filing as a dataset."
  (:require [clojure.string :as str]
            [edgar.filing :as filing]
            [edgar.text :as text]
            [tech.v3.dataset :as ds])
  (:import [java.io StringReader]
           [javax.xml.stream XMLInputFactory XMLStreamConstants XMLStreamReader]))

(def ^:private instance-namespace "http://www.xbrl.org/2003/instance")
(def ^:private link-namespace "http://www.xbrl.org/2003/linkbase")
(def ^:private schema-instance-namespace "http://www.w3.org/2001/XMLSchema-instance")

(defn- stream-reader
  "A streaming XML reader over a string, with DTDs and external entities
   off (filings are third-party documents)."
  ^XMLStreamReader [^String xml]
  (let [factory (doto (XMLInputFactory/newInstance)
                  (.setProperty XMLInputFactory/SUPPORT_DTD false)
                  (.setProperty XMLInputFactory/IS_SUPPORTING_EXTERNAL_ENTITIES false)
                  (.setProperty XMLInputFactory/IS_NAMESPACE_AWARE true)
                  (.setProperty XMLInputFactory/IS_COALESCING true))
        ;; a byte order mark before the declaration is no XML
        xml (cond-> xml (str/starts-with? xml "\uFEFF") (subs 1))]
    (.createXMLStreamReader factory (StringReader. xml))))

(defn- element-text
  "The text inside the element the reader stands on, that of nested elements
   included, or nil when keep? is false (the text is then only passed over).
   Leaves the reader on the element's end tag."
  [^XMLStreamReader r keep?]
  (let [sb (when keep? (StringBuilder.))]
    (loop [depth 1]
      (let [event (.next r)]
        (cond
          (= event XMLStreamConstants/START_ELEMENT) (recur (inc depth))
          (= event XMLStreamConstants/END_ELEMENT) (when (> depth 1) (recur (dec depth)))
          (or (= event XMLStreamConstants/CHARACTERS) (= event XMLStreamConstants/CDATA))
          (do (when sb (.append sb (.getText r)))
              (recur depth))
          :else (recur depth))))
    (some-> sb str)))

(defn- iso-date
  "The date of a period element: \"2026-09-26\", also when a time follows."
  [s]
  (let [s (str/trim (str s))]
    (when (re-find #"^\d{4}-\d{2}-\d{2}" s)
      (subs s 0 10))))

(defn- read-context
  "The context the reader stands on, as {:start :end :dimensions}: :start is
   nil for a point in time, and :dimensions maps each axis to its member, both
   as written in the filing (\"us-gaap:StatementBusinessSegmentsAxis\"
   \"aapl:AmericasSegmentMember\"); the member of a typed axis is its value.
   Filings before about 2010 put the members into <scenario>, later ones into
   <segment>: both are read."
  [^XMLStreamReader r]
  (loop [context {:start nil :end nil :dimensions {}}]
    (let [event (.next r)]
      (cond
        (= event XMLStreamConstants/START_ELEMENT)
        (case (.getLocalName r)
          "startDate" (recur (assoc context :start (iso-date (element-text r true))))
          ("endDate" "instant") (recur (assoc context :end (iso-date (element-text r true))))
          ("explicitMember" "typedMember")
          (let [axis (.getAttributeValue r nil "dimension")]
            (recur (assoc-in context [:dimensions axis] (str/trim (element-text r true)))))
          (recur context))

        (and (= event XMLStreamConstants/END_ELEMENT) (= "context" (.getLocalName r)))
        context

        :else (recur context)))))

(defn- measure-name
  "\"iso4217:USD\" -> \"USD\", \"xbrli:shares\" -> \"shares\": the unit names of
   the company-facts endpoint."
  [s]
  (let [s (str/trim (str s))
        i (str/last-index-of s ":")]
    (if i (subs s (inc i)) s)))

(defn- read-unit
  "The unit the reader stands on, as the company-facts endpoint spells it:
   \"USD\", \"shares\", \"pure\", \"USD/shares\"."
  [^XMLStreamReader r]
  (loop [numerator [] denominator [] below? false]
    (let [event (.next r)]
      (cond
        (= event XMLStreamConstants/START_ELEMENT)
        (case (.getLocalName r)
          "unitNumerator" (recur numerator denominator false)
          "unitDenominator" (recur numerator denominator true)
          "measure" (let [m (measure-name (element-text r true))]
                      (if below?
                        (recur numerator (conj denominator m) below?)
                        (recur (conj numerator m) denominator below?)))
          (recur numerator denominator below?))

        (and (= event XMLStreamConstants/END_ELEMENT) (= "unit" (.getLocalName r)))
        (cond-> (str/join "*" numerator)
          (seq denominator) (str "/" (str/join "*" denominator)))

        :else (recur numerator denominator below?)))))

(defn- parse-number
  "The value of a numeric fact: a Long when it is a whole number, else a
   Double; nil when it is no number."
  [s]
  (let [s (str/trim (str s))]
    (or (when (re-matches #"[-+]?\d{1,18}" s) (parse-long s))
        (parse-double s))))

(defn- text-block?
  "True for the concept of a whole note or table, whose value is its HTML."
  [concept]
  (str/ends-with? concept "TextBlock"))

(defn- read-fact
  "The fact the reader stands on, or nil when the element is none (no context)
   or has no value (xsi:nil). A fact with a unit is a number under :val, any
   other one text under :text; the HTML of a text block is only read with
   text-blocks?, and is nil otherwise."
  [^XMLStreamReader r text-blocks?]
  (let [taxonomy (.getPrefix r)
        concept (.getLocalName r)
        context (.getAttributeValue r nil "contextRef")
        unit (.getAttributeValue r nil "unitRef")
        decimals (.getAttributeValue r nil "decimals")
        nil-value? (= "true" (.getAttributeValue r schema-instance-namespace "nil"))
        block? (text-block? concept)
        value (element-text r (or text-blocks? (not block?)))]
    (when (and context (not nil-value?))
      (cond-> {:taxonomy taxonomy :concept concept :context context}
        unit (assoc :unit-ref unit :val (parse-number value)
                    :decimals (some-> decimals str/trim parse-long))
        (and (not unit) block?) (assoc :text-block? true :text value)
        (and (not unit) (not block?)) (assoc :text (some-> value str/trim))))))

(defn- skip-element
  [^XMLStreamReader r]
  (element-text r false))

(defn- precision
  "How exact a fact is, for choosing among repeats: more decimals are better,
   and none stated (INF, or a text fact) counts as exact."
  ^long [fact]
  (long (or (:decimals fact) Long/MAX_VALUE)))

(defn- without-repeats
  "One fact per concept, context and unit, in the order of first appearance.
   Filings state a figure wherever it is shown, and each time is a fact of
   its own; of several the most exact one is kept."
  [facts]
  (let [fact-key (juxt :taxonomy :concept :context :unit-ref)
        best (reduce (fn [m fact]
                       (let [k (fact-key fact)
                             old (m k)]
                         (if (and old (>= (precision old) (precision fact)))
                           m
                           (assoc m k fact))))
                     {} facts)]
    (->> facts (map fact-key) distinct (mapv best))))

(defn parse
  "Parse the XML of an XBRL instance document (a string) into a vector of
   facts, in the order of the document, each a map with
     :taxonomy   - the prefix of the concept: \"us-gaap\", \"ifrs-full\", \"dei\"
                   (cover page), \"srt\", \"ecd\" (executive pay) ..., or the
                   company's own, such as \"aapl\"
     :concept    - the name of the concept, \"Assets\"
     :dimensions - {axis member}, {} for a value of the whole company;
                   names as in the filing, with their prefix
     :unit       - \"USD\", \"shares\", \"USD/shares\", \"pure\" ...; nil for text
     :start :end - the period, ISO dates; :start is nil for a point in time
     :val        - the number of a numeric fact, else nil
     :text       - the text of any other fact, else nil
     :decimals   - how exact :val is, as the filing states it: -6 is rounded
                   to millions, 2 to cents; nil when not stated or exact
   Facts without a value (xsi:nil) are left out, and of a figure the filing
   states several times one fact is kept.

   Options:
     :text-blocks? - also the facts that hold a whole note or table (concepts
                     that end in TextBlock), their HTML under :text; default
                     false, which leaves these facts out"
  [^String xml & {:keys [text-blocks?]}]
  (with-open [r (stream-reader xml)]
    (loop [contexts {} units {} facts (transient []) depth 0]
      (if-not (.hasNext r)
        (->> (persistent! facts)
             without-repeats
             (mapv (fn [{:keys [context unit-ref] :as fact}]
                     (let [{:keys [start end dimensions]} (contexts context)]
                       (-> (merge {:val nil :text nil :decimals nil} fact)
                           (dissoc :context :unit-ref :text-block?)
                           (assoc :dimensions (or dimensions {})
                                  :unit (some-> unit-ref units)
                                  :start start :end end))))))
        (let [event (.next r)]
          (cond
            (and (= event XMLStreamConstants/START_ELEMENT) (zero? depth))
            (recur contexts units facts 1)

            ;; a child of the root; each branch reads up to its end tag
            (= event XMLStreamConstants/START_ELEMENT)
            (let [uri (.getNamespaceURI r)
                  local (.getLocalName r)]
              (cond
                (and (= uri instance-namespace) (= local "context"))
                (let [id (.getAttributeValue r nil "id")]
                  (recur (assoc contexts id (read-context r)) units facts depth))

                (and (= uri instance-namespace) (= local "unit"))
                (let [id (.getAttributeValue r nil "id")]
                  (recur contexts (assoc units id (read-unit r)) facts depth))

                ;; schema references, footnotes
                (or (= uri instance-namespace) (= uri link-namespace))
                (do (skip-element r)
                    (recur contexts units facts depth))

                :else
                (let [fact (read-fact r text-blocks?)]
                  (recur contexts units
                         (if (and fact (or text-blocks? (not (:text-block? fact))))
                           (conj! facts fact)
                           facts)
                         depth))))

            (= event XMLStreamConstants/END_ELEMENT)
            (recur contexts units facts (dec depth))

            :else (recur contexts units facts depth)))))))

;;; ---------------------------------------------------------------------------
;;; The instance document of a filing
;;; ---------------------------------------------------------------------------

(defn instance-document
  "The index entry of the filing's XBRL instance document, or nil when the
   filing has none: the exhibit EX-101.INS of a filing before inline XBRL,
   else the instance the SEC extracts from the inline-XBRL document
   (*_htm.xml)."
  [filing]
  (let [docs (filing/filing-xbrl-docs filing)]
    (or (first (filter #(= "EX-101.INS" (:type %)) docs))
        (first (filter #(str/ends-with? (str (:name %)) "_htm.xml") docs)))))

(def ^:private fact-columns
  [:taxonomy :concept :dimensions :unit :start :end :val :text :decimals])

(defn- name-set
  "A :concept or :axis option (a string or a collection of strings) as a set
   of names without prefix; nil stays nil."
  [x]
  (when x
    (into #{} (map measure-name) (if (string? x) [x] x))))

(defn- facts-dataset
  [facts dataset-name]
  (let [d (ds/->dataset (vec facts) {:dataset-name dataset-name})]
    (if (seq facts)
      (ds/select-columns d fact-columns)
      d)))

(defn filing-facts
  "The facts of one filing as a dataset, from its XBRL instance document; an
   empty dataset when the filing has none. Columns, as parse describes them:
   :taxonomy :concept :dimensions :unit :start :end :val :text :decimals.

   Options:
     :concept      - a concept name or a collection of them (\"Revenues\");
                     default all
     :axis         - an axis name or a collection of them, with or without
                     prefix (\"StatementBusinessSegmentsAxis\"): only the
                     facts broken down along one of these axes
     :dimensions?  - false: only the values of the whole company, those
                     without any axis; true: only those with one; default
                     both
     :text-blocks? - also the facts that hold a whole note or table (concepts
                     that end in TextBlock), as readable text under :text;
                     default false"
  [filing & {:keys [concept axis dimensions? text-blocks?]}]
  (let [doc (instance-document filing)
        concepts (name-set concept)
        axes (name-set axis)
        readable (fn [{:keys [concept text] :as fact}]
                   (cond-> fact
                     (and text (text-block? concept))
                     (assoc :text (text/html-text (text/parse-html text)))))
        facts (when doc
                (cond->> (parse (filing/filing-document filing (:name doc))
                                :text-blocks? text-blocks?)
                  concepts (filter #(concepts (:concept %)))
                  axes (filter #(some axes (map measure-name (keys (:dimensions %)))))
                  (some? dimensions?) (filter #(= (boolean dimensions?)
                                                  (boolean (seq (:dimensions %)))))
                  text-blocks? (map readable)))]
    (facts-dataset facts (str (:accessionNumber filing) " facts"))))
