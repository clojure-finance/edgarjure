(ns edgar.filing
  (:require [edgar.core :as core]
            [edgar.text :as text]
            [clojure.string :as str]
            [hickory.select :as sel]
            [babashka.fs :as fs]))

;;; ---------------------------------------------------------------------------
;;; Filing index — list of documents in a single filing
;;; HTML index page:
;;;   https://www.sec.gov/Archives/edgar/data/{cik}/{acc-no-dashes}/{acc-no}-index.html
;;; ---------------------------------------------------------------------------

(defn filing-index-url
  "Build the HTML submission index URL for a filing."
  [{:keys [cik accessionNumber]}]
  (core/archive-url cik accessionNumber (str accessionNumber "-index.html")))

(defn- parse-filing-index-html
  "Parse an HTML filing index page into
   {:files [...] :formType \"...\" :filingDate \"YYYY-MM-DD\"
    :filers [{:name \"...\" :role \"Filer\" :cik \"0000829224\"} ...]}.
   :role is EDGAR's label for the entity: Filer, Subject, Filed by, Issuer,
   Reporting, ..."
  [html]
  (let [tree (text/parse-html html)
        node-str (fn [n] (str/trim (apply str (filter string? (tree-seq map? :content n)))))
        ;; capture the full form type — multi-word forms exist (SCHEDULE 13D,
        ;; SC 13D, S-1 MEF, N-CSRS); a \" - description\" suffix is dropped
        form-type (some->> (sel/select (sel/tag :strong) tree)
                           (map #(str/trim (text/node-text %)))
                           (some #(second (re-matches #"Form\s+(.+?)(?:\s+-\s.*)?" %))))
        filing-date (some->> (map vector
                                  (map node-str (sel/select (sel/class "infoHead") tree))
                                  (map node-str (sel/select (sel/class "info") tree)))
                             (some (fn [[k v]] (when (= k "Filing Date") (not-empty v)))))
        ;; one companyName span per entity: "STARBUCKS CORP (Filer) CIK: 0000829224 (see all ...)"
        filers (->> (sel/select (sel/class "companyName") tree)
                    (keep #(when-let [[_ nm role cik] (re-find #"(?s)^\s*(.*?)\s*\(\s*([^)]+?)\s*\)\s*CIK\s*:\s*(\d{10})"
                                                               (text/node-text %))]
                             {:name nm :role role :cik (core/pad-cik cik)}))
                    vec)
        rows (sel/select (sel/descendant (sel/tag :table) (sel/tag :tr)) tree)
        files (->> rows
                   (map (fn [row]
                          (let [cells (sel/select (sel/child (sel/tag :td)) row)
                                texts (mapv #(str/trim (text/node-text %)) cells)]
                            (when (= 5 (count texts))
                              {:sequence (nth texts 0)
                               :description (nth texts 1)
                               :name (let [doc-cell (nth cells 2 nil)
                                           a-node (first (when doc-cell
                                                           (sel/select (sel/tag :a) doc-cell)))]
                                       (if a-node
                                         (str/trim (text/node-text a-node))
                                         (let [t (str/trim (text/node-text doc-cell))]
                                           (when-not (str/blank? t) t))))
                               :type (nth texts 3)
                               :size (nth texts 4)}))))
                   (remove nil?)
                   (remove #(= "Seq" (:sequence %)))
                   (remove #(str/blank? (:name %)))
                   (remove #(str/blank? (:size %))))]
    {:files files :formType form-type :filingDate filing-date :filers filers}))

(defn filing-index
  "Fetch the filing index — list of all documents/attachments in a filing.
   Returns a map with :files (seq of {:sequence :name :type :description :size}),
   :formType (the SEC form type string), :filingDate, and :filers (the
   entities the filing is associated with, as {:name :role :cik})."
  [filing]
  (parse-filing-index-html
   (core/edgar-get (filing-index-url filing) :raw? true)))

(defn primary-doc
  "Return the primary document entry from a filing index: sequence 1, or
   for filings that list no documents (pre-2001) the complete submission
   text file."
  [index]
  (or (first (filter #(= "1" (str (:sequence %))) (:files index)))
      (first (filter #(= "Complete submission text file" (:description %)) (:files index)))))

;;; ---------------------------------------------------------------------------
;;; Filing content access
;;; ---------------------------------------------------------------------------

(defn filing-doc-url
  "Build the SEC archives URL for a specific document within a filing.
   doc-name is the filename as it appears in the filing index (e.g. \"goog-20260304.htm\", \"R2.htm\").
   Use (filing-index filing) to discover available document names."
  [{:keys [cik accessionNumber]} doc-name]
  (core/archive-url cik accessionNumber doc-name))

(defn submission-documents
  "The documents in a complete submission text file, in order, as maps of
   :type, :sequence and :description (\"\" when not given) and :body, the text
   between the <TEXT> tags. A document ends where the next one begins, also
   when its closing tag is missing."
  [submission]
  (for [doc (rest (str/split submission #"(?m)^<DOCUMENT>"))
        :let [[head body] (str/split doc #"(?m)^<TEXT>" 2)
              tag (fn [t] (str/trim (or (second (re-find (re-pattern (str "(?m)^<" t ">(.*)$")) head)) "")))]]
    {:type (tag "TYPE")
     :sequence (tag "SEQUENCE")
     :description (tag "DESCRIPTION")
     :body (first (str/split (or body "") #"(?m)^</(?:TEXT|DOCUMENT)>" 2))}))

(defn- submission-only
  "The name of the complete submission text file when the index lists no
   documents (pre-2001), else nil."
  [index]
  (let [{:keys [sequence name]} (primary-doc index)]
    (when (and name (not= "1" (str sequence)))
      name)))

(defn filing-html
  "Fetch the primary document of a filing as a string — HTML for most
   forms, XML for the structured forms (3/4/5, 13F, 13D/G), plain text for
   pre-2001 filings. When the index lists only the complete submission text
   file (pre-2001), it is the first document in that file, without the
   exhibits."
  [filing]
  (let [idx (filing-index filing)
        primary (primary-doc idx)]
    (when primary
      (let [content (core/edgar-get (filing-doc-url filing (:name primary)) :raw? true)]
        (or (when (submission-only idx)
              (:body (first (submission-documents content))))
            content)))))

(defn filing-text
  "Fetch the primary document of a filing as plain text (HTML stripped).
   Paragraphs and other block elements are separated by a blank line, <br>
   and table rows by a line break, table cells by a space. Scripts, styles
   and comments are left out. A plain-text filing keeps its lines, without
   the SGML tags. The page headers of the filing are left out (see
   edgar.text/running-headers and plain-headers)."
  [filing]
  (when-let [html (filing-html filing)]
    (if (text/plain-content? html)
      (text/plain-text (text/without-plain-headers html))
      (text/html-text (text/parse-html html)))))

(defn filing-document
  "Fetch a specific named document from a filing as a string. A name such as
   \"0000891618-98-001346.txt#4\", as filing-exhibits gives for pre-2001
   filings, is the fourth document in that complete submission text file; nil
   when it has fewer."
  [filing doc-name & {:keys [raw?] :or {raw? true}}]
  (if-let [[_ file n] (re-matches #"(.+\.txt)#(\d+)" doc-name)]
    (:body (nth (submission-documents (core/edgar-get (filing-doc-url filing file) :raw? true))
                (dec (parse-long n)) nil))
    (core/edgar-get (filing-doc-url filing doc-name) :raw? raw?)))

;;; ---------------------------------------------------------------------------
;;; Filing save to disk (sec-edgar-downloader analog)
;;; ---------------------------------------------------------------------------

(def ^:private binary-extensions
  #{".pdf" ".xls" ".xlsx" ".zip" ".gif" ".jpg" ".jpeg" ".png" ".doc" ".docx"})

(defn- binary-filename?
  "Return true if the filename has a known binary extension."
  [name]
  (let [lower (str/lower-case (str name))]
    (boolean (some #(str/ends-with? lower %) binary-extensions))))

(defn- save-doc!
  "Fetch a single filing document and write it to out-file.
   Binary files (PDF, images, Office docs, ZIP) are written as raw bytes.
   Text files (HTML, XML, TXT) are written as strings via spit."
  [filing doc out-file]
  (let [url (filing-doc-url filing (:name doc))]
    (if (binary-filename? (:name doc))
      (fs/write-bytes out-file (core/edgar-get-bytes url))
      (spit (str out-file)
            (core/edgar-get url :raw? true)))))

(defn save-dir
  "Return the directory a filing is saved under by filing-save! and
   filing-save-all!: dir/{form}/{cik}/{accession-no}. A \"/\" in the form
   type is replaced by \"_\" so an amendment (\"10-K/A\" → \"10-K_A\") stays
   a single directory level next to its original form."
  [filing dir]
  (fs/path dir
           (str/replace (str (:form filing)) "/" "_")
           (str (:cik filing))
           (str (:accessionNumber filing))))

(defn filing-save!
  "Download a filing's primary document to a directory.
   Creates subdirectory structure: dir/{form}/{cik}/{accession-no}/{filename}
   (see save-dir; \"10-K/A\" is saved under \"10-K_A\").
   Returns the saved file path, or nil if the filing has no primary document."
  [filing dir]
  (let [idx (filing-index filing)
        primary (primary-doc idx)]
    (when primary
      (let [out-dir (save-dir filing dir)
            out-file (fs/path out-dir (:name primary))]
        (fs/create-dirs out-dir)
        (save-doc! filing primary out-file)
        (str out-file)))))

(defn filing-save-all!
  "Download all documents in a filing to a directory (layout as in
   filing-save!), including the complete submission text file (the whole
   filing as one SGML file). Duplicate filenames in the index are
   deduplicated (last entry wins). Returns a seq of saved file paths."
  [filing dir]
  (let [idx (filing-index filing)
        out-dir (save-dir filing dir)
        unique-docs (vals (into {} (map (juxt :name identity) (:files idx))))]
    (fs/create-dirs out-dir)
    (doall
     (for [doc unique-docs
           :when (:name doc)]
       (let [out-file (fs/path out-dir (:name doc))]
         (save-doc! filing doc out-file)
         (str out-file))))))

;;; ---------------------------------------------------------------------------
;;; Exhibit and XBRL document access
;;; ---------------------------------------------------------------------------

(defn- filing-files
  "The files of a filing's index. When it lists only the complete submission
   text file (pre-2001), the documents in that file, each named by the file
   and its place in it (\"0000891618-98-001346.txt#4\")."
  [filing]
  (let [idx (filing-index filing)
        file (submission-only idx)]
    (if file
      (map-indexed (fn [i {:keys [body] :as doc}]
                     (-> (dissoc doc :body)
                         (assoc :name (str file "#" (inc i))
                                :size (str (count body)))))
                   (submission-documents (core/edgar-get (filing-doc-url filing file) :raw? true)))
      (:files idx))))

(defn filing-exhibits
  "Return all exhibit entries of a filing as a seq of maps.
   Each map has :name :type :description :sequence :size.
   Exhibits have :type values beginning with \"EX-\" (e.g. \"EX-21\", \"EX-31.1\").
   Fetch an exhibit's content with (filing-document filing (:name exhibit)).
   When the index lists only the complete submission text file (pre-2001), they
   are read from that file."
  [filing]
  (filter #(some-> (:type %) (str/starts-with? "EX-")) (filing-files filing)))

(defn filing-exhibit
  "Return the first exhibit entry matching exhibit-type (e.g. \"EX-21\").
   Returns nil if no matching exhibit is found.
   Fetch its content with (filing-document filing (:name exhibit))."
  [filing exhibit-type]
  (first (filter #(= exhibit-type (:type %)) (filing-files filing))))

(defn filing-xbrl-docs
  "Return all XBRL-related document entries from a filing's index as a seq of maps.
   Covers EX-101.* linkbases (instance, schema, calculation, label,
   presentation, definition), .xsd schema files, and the instance SEC
   extracts from an inline-XBRL document (*_htm.xml, :type \"XML\")."
  [filing]
  (let [idx (filing-index filing)]
    (->> (:files idx)
         (filter #(or (some-> (:type %) (str/starts-with? "EX-101"))
                      (some-> (:name %) (str/ends-with? ".xsd"))
                      (some-> (:name %) (str/ends-with? "_htm.xml")))))))

;;; ---------------------------------------------------------------------------
;;; Form-type dispatch — edgar.filing/obj
;;; Parsers for specific form types live in edgar.forms.*
;;; This multimethod is the extension point.
;;; ---------------------------------------------------------------------------

(def ^:private filer-role-priority
  "EDGAR entity roles, most to least likely to be the company a filing is about."
  ["Filer" "Subject" "Issuer" "Reporting" "Filed by"])

(defn- primary-cik
  "Pick the CIK a filing is about from a filing index's :filers.
   Returns nil when :filers is empty."
  [filers]
  (or (some (fn [role] (some #(when (= role (:role %)) (:cik %)) filers))
            filer-role-priority)
      (:cik (first filers))))

(defn filing-by-accession
  "Hydrate a filing map from an accession number string.
   Accepts dashed \"XXXXXXXXXX-YY-ZZZZZZ\" or undashed 18-digit format.
   Returns a filing map with :cik :accessionNumber :form :primaryDocument
   :filingDate :url :filers, ready for filing-html, filing-text, filing-obj,
   extract-items, etc. :cik and every :filers :cik are zero-padded 10-digit
   strings.
   Throws ex-info with ::not-found if the accession number does not exist
   (the SEC answers 403 or 404); other HTTP failures propagate unchanged.

   The first 10 digits of an accession number are the SUBMITTER's CIK, which
   for agent-filed documents (e.g. 0001193125... = Donnelley) is a filing
   agent whose archive path does not serve the documents. :cik is therefore
   taken from the entities the filing index lists, preferring the Filer, then
   Subject, Issuer, Reporting and Filed-by roles (a Form 4 resolves to the
   issuer, a DFAN14A to the target company). All listed entities are in
   :filers as {:name :role :cik}."
  [accession-number]
  (let [acc-dashed (core/dashed-accession accession-number)
        submitter-cik (core/pad-cik (subs acc-dashed 0 10))
        ;; the index page resolves under the submitter's path, documents may not
        idx (try
              (filing-index {:cik submitter-cik :accessionNumber acc-dashed})
              (catch clojure.lang.ExceptionInfo e
                (if (contains? #{403 404} (:status (ex-data e)))
                  (throw (ex-info "Filing not found"
                                  {:type ::not-found
                                   :accession-number accession-number}
                                  e))
                  (throw e))))
        primary (primary-doc idx)
        form-type (or (:formType idx)
                      (throw (ex-info "Could not determine form type from filing index"
                                      {:type ::not-found
                                       :accession-number accession-number})))
        m {:cik (or (primary-cik (:filers idx)) submitter-cik)
           :accessionNumber acc-dashed
           :form form-type
           :primaryDocument (:name primary)
           :filingDate (:filingDate idx)
           :filers (:filers idx)}]
    (assoc m :url (when (:primaryDocument m)
                    (filing-doc-url m (:primaryDocument m))))))

(defmulti filing-obj
  "Parse a filing into a structured form-specific map.
   Dispatches on the :form key of the filing map."
  :form)

(defmethod filing-obj :default [filing]
  {:form (:form filing)
   :raw-html (filing-html filing)})
