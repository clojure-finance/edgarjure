(ns edgar.util
  "Internal helpers shared by the statement, panel and validation namespaces:
   lenient date parsing, observation-window arithmetic, restatement
   deduplication and column-ordered dataset construction. Not part of the
   public API."
  (:require [clojure.string :as str]
            [tech.v3.dataset :as ds])
  (:import [java.time LocalDate]
           [java.time.temporal ChronoUnit]))

(defn warn!
  "Print a warning to *err*, for a result that is less than what was asked for
   but no error."
  [& msg]
  (binding [*out* *err*]
    (println (apply str "edgarjure: " msg))))

(defn parse-date
  "Parse an ISO date (string, LocalDate or anything whose str is ISO).
   Returns nil for nil, blank or unparseable input."
  ^LocalDate [d]
  (cond
    (nil? d) nil
    (instance? LocalDate d) d
    :else (let [s (str d)]
            (when-not (empty? s)
              (try (LocalDate/parse s) (catch Exception _ nil))))))

(defn days-between
  "Signed number of days from LocalDate a to LocalDate b."
  ^long [^LocalDate a ^LocalDate b]
  (.between ChronoUnit/DAYS a b))

(defn window-days
  "Length in days of a row's :start..:end window; -1 for instant rows (and
   for unparseable dates), so any duration window outranks them."
  ^long [row]
  (let [s (parse-date (:start row))
        e (parse-date (:end row))]
    (if (and s e) (days-between s e) -1)))

(defn duration-months
  "Classify a duration row's window as 3, 6, 9 or 12 months, or nil when the
   row is instant or does not resemble a whole number of fiscal quarters.
   Ranges are tolerant of 52/53-week fiscal calendars."
  [row]
  (let [days (window-days row)]
    (cond
      (<= 75 days 115) 3
      (<= 160 days 200) 6
      (<= 250 days 290) 9
      (<= 340 days 380) 12
      :else nil)))

(defn quarterly-window?
  "True for a 3-, 6- or 9-month window. A 10-K's facts carry such
   quarterly-footnote windows alongside its fiscal-year figures."
  [row]
  (contains? #{3 6 9} (duration-months row)))

(defn filed-on-or-before?
  "True when the row's :filed date is on or before as-of (ISO strings)."
  [as-of row]
  (not (pos? (compare (str (:filed row)) (str as-of)))))

(def ^:private transition-forms
  "The reports on a transition period, after a change of the fiscal year
   end, by the form they stand in for."
  {"10-KT" "10-K" "10-QT" "10-Q"})

(defn annual-report?
  "True for the form of a fact from an annual report itself, not from an
   amendment: \"10-K\" or \"10-KT\"."
  [fact-form]
  (= "10-K" (get transition-forms fact-form fact-form)))

(defn form-or-amendment?
  "True when a fact's form is the requested one, its amendment or its
   transition report: \"10-K\" takes \"10-K/A\" too, since a restatement often
   comes in an amendment, months before the next 10-K repeats it, and
   \"10-KT\" (with \"10-KT/A\"), the annual report of a company that changes
   the end of its fiscal year; \"10-Q\" takes \"10-QT\" in the same way. A
   narrower form takes less: \"10-KT\" itself and its amendment, \"10-K/A\"
   only itself."
  [form fact-form]
  (let [fact (str fact-form)
        bare (cond-> fact (str/ends-with? fact "/A") (subs 0 (- (count fact) 2)))]
    (or (= form fact)
        (= form bare)
        (= form (transition-forms bare)))))

(defn preferred-observation?
  "True when observation a should replace b as the value of a wide cell:
   the longer window wins; for the same window length the later :filed
   wins."
  [a b]
  (let [c (compare (window-days a) (window-days b))]
    (if (zero? c)
      (pos? (compare (str (:filed a)) (str (:filed b))))
      (pos? c))))

(defn latest-filed
  "Keep the most recently :filed row per (key-fn row) group (restatement
   deduplication; among equal :filed dates the later row wins). Returns a
   seq of rows in unspecified order."
  [key-fn rows]
  (->> rows
       (group-by key-fn)
       (map (fn [[_ group]]
              (reduce #(if (pos? (compare (str (:filed %1)) (str (:filed %2)))) %1 %2)
                      group)))))

(defn ordered-dataset
  "Build a dataset from row maps with columns in a deterministic order:
   the columns named in leading-cols first (those present in the rows), then
   every other key, ordered by rank-fn (default: (str key)). Avoids the
   hash-map key order ds/->dataset otherwise inherits from wide rows."
  ([rows leading-cols] (ordered-dataset rows leading-cols str nil))
  ([rows leading-cols rank-fn] (ordered-dataset rows leading-cols rank-fn nil))
  ([rows leading-cols rank-fn opts]
   (let [rows (vec rows)
         present (into #{} (mapcat keys) rows)
         lead (filterv present leading-cols)
         lead-set (set lead)
         others (sort-by rank-fn (remove lead-set present))
         d (if opts (ds/->dataset rows opts) (ds/->dataset rows))]
     (if (empty? rows)
       d
       (ds/select-columns d (into lead others))))))
