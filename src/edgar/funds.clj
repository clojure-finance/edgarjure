(ns edgar.funds
  "Mutual funds and ETFs: from a ticker to the fund (series) and its filings.

   A fund is a series of a registrant (trust) with a CIK, and has one or more
   share classes, each with a ticker. The SEC lists the filings of a CIK for
   all series together; those of one series come from the EDGAR company
   browser, which takes a series id in place of a CIK."
  (:require [clojure.string :as str]
            [edgar.company :as company]
            [edgar.core :as core]
            [edgar.forms.xml :as xml]))

(def ^:private fund-tickers-url
  (str core/base-url "/files/company_tickers_mf.json"))

(def ^:private browse-url (str core/base-url "/cgi-bin/browse-edgar"))

(def ^:private classes-cache (atom nil))

(defn- classes
  "Every share class with a ticker, as {:cik :series-id :class-id :ticker}."
  []
  (or @classes-cache
      (let [{:keys [fields data]} (core/edgar-get fund-tickers-url)
            ks (mapv {"cik" :cik "seriesId" :series-id "classId" :class-id "symbol" :ticker} fields)]
        (reset! classes-cache
                (mapv #(update (zipmap ks %) :cik core/pad-cik) data)))))

(core/register-cache-clearer! ::classes #(reset! classes-cache nil))

(defn- normalize
  [id]
  (str/upper-case (str/trim (str id))))

(defn- series-id?
  [id]
  (boolean (re-matches #"S\d{9}" id)))

(defn fund
  "The fund of a ticker (\"VFINX\"), series id (\"S000002839\") or class id
   (\"C000007773\"), or nil when the SEC's list of fund tickers does not have
   it:
     {:cik       \"0000036405\", the trust
      :series-id \"S000002839\", the fund
      :class-id  \"C000007773\", the share class of the ticker
      :ticker    \"VFINX\"
      :classes   [{:class-id :ticker} ...], every class of the fund with a
                 ticker}
   :class-id and :ticker are nil when a series id is given."
  [id]
  (let [id (normalize id)
        k (cond (series-id? id) :series-id (re-matches #"C\d{9}" id) :class-id :else :ticker)]
    (when-let [found (first (filter #(= id (k %)) (classes)))]
      (assoc (if (= k :series-id) (assoc found :class-id nil :ticker nil) found)
             :classes (into []
                            (comp (filter #(= (:series-id found) (:series-id %)))
                                  (map #(select-keys % [:class-id :ticker])))
                            (classes))))))

(defn- parse-feed
  "Filing maps of an Atom page of the EDGAR company browser."
  [body series-id]
  (let [root (xml/parse-str body)
        info (xml/find-tag root :company-info)
        cik (some-> (xml/child-text info :cik) core/pad-cik)
        company-name (xml/child-text info :conformed-name)]
    (mapv (fn [entry]
            {:cik cik
             :companyName company-name
             :series-id series-id
             :form (xml/tag-text entry :filing-type)
             :accessionNumber (xml/tag-text entry :accession-number)
             :filingDate (xml/tag-text entry :filing-date)})
          (xml/find-tags root :entry))))

(def ^:private page-size
  "The browser takes 10, 20, 40, 80 or 100 and refuses other numbers."
  100)

(defn- feed-pages
  "Lazy seq of the filings of a series, newest first, a page per request."
  [series-id form start]
  (lazy-seq
   (let [url (str browse-url "?action=getcompany&CIK=" series-id
                  "&type=" (core/url-encode (or form "")) "&owner=include&count=" page-size
                  "&start=" start "&output=atom")
         ;; the list grows with every filing, so it must not go to the cache
         ;; for documents, which keeps them for a month
         page (parse-feed (core/edgar-get url :raw? true :cache :none) series-id)]
     (concat page
             (when (= page-size (count page))
               (feed-pages series-id form (+ (long start) (long page-size))))))))

(defn fund-filings
  "Lazy seq of the filings of one fund, newest first, as filing maps
   {:cik :companyName :series-id :form :accessionNumber :filingDate}; :cik and
   :companyName are the trust's. Takes a ticker, a series id or a class id.
   Options:
     :form            - exact form type, e.g. \"NPORT-P\", \"N-CSR\", \"485BPOS\"
     :start-date      - \"YYYY-MM-DD\"; filed on or after it
     :end-date        - \"YYYY-MM-DD\"; filed on or before it
     :include-amends? - also amendments (default false; implied when :form is
                        one)
     :limit           - at most n filings
   Throws ex-info with :type :edgar.company/unknown-ticker for an unknown
   fund."
  [id & {:keys [form start-date end-date include-amends? limit]}]
  (let [norm (normalize id)
        series (if (series-id? norm)
                 norm
                 (or (:series-id (fund norm))
                     (throw (ex-info (str "Unknown fund: " id)
                                     {:type ::company/unknown-ticker :ticker id}))))
        amended? #(str/ends-with? (str %) "/A")
        amends? (or include-amends? (amended? form))]
    ;; the browser lists some filings twice
    (cond->> (distinct (feed-pages series form 0))
      start-date (take-while #(>= (compare (:filingDate %) start-date) 0))
      end-date (filter #(<= (compare (:filingDate %) end-date) 0))
      (not amends?) (remove (comp amended? :form))
      ;; the browser matches the beginning of the form type
      form (filter #(or (= form (:form %)) (and amends? (= (str form "/A") (:form %)))))
      limit (take limit))))
