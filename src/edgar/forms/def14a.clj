(ns edgar.forms.def14a
  "Executive pay from proxy statements (DEF 14A): the Summary Compensation
   Table, which every US company has to show since the rules of December 2006,
   with fixed columns. The same table stands in Item 11 of a 10-K that does not
   refer to a proxy statement, so executive-compensation takes any filing.

   The table is plain HTML without tags, and every company lays it out in its
   own way, so reading it is heuristic: :adds-up? of each row says whether the
   parts sum to the total.

   Usage:
     (require '[edgar.forms.def14a])    ; side-effectful load registers methods
     (edgar.filing/filing-obj filing)   ; => {:form \"DEF 14A\" :executive-compensation <dataset>}"
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [edgar.filing :as filing]
            [edgar.instance :as instance]
            [edgar.tables :as tables]
            [edgar.text :as text]
            [hickory.select :as sel]
            [tech.v3.dataset :as ds]))

;;; ---------------------------------------------------------------------------
;;; Cells: line breaks kept, marks of notes dropped
;;; ---------------------------------------------------------------------------

(def ^:private line-mark
  "Stands for a line break inside a cell: edgar.tables folds white space, and
   the lines of a cell are the name and the position, or one year each."
  "\u2028")

(defn- superscript?
  [node]
  (or (= :sup (:tag node))
      (and (#{:font :span} (:tag node))
           (some->> (get-in node [:attrs :style])
                    (re-find #"(?i)vertical-align:\s*(?:super|text-top|top)")))))

(defn- mark-lines
  "The table node with a line-mark at every line break and without
   superscripts, the marks of notes: \"1,234,567\" with a raised 4 would read
   1,234,5674."
  [table]
  (walk/prewalk
   (fn [node]
     (cond
       (not (map? node)) node
       (superscript? node) ""
       (= :br (:tag node)) line-mark
       (#{:p :div} (:tag node)) (update node :content #(concat [line-mark] % [line-mark]))
       :else node))
   table))

(defn- lines
  [cell]
  (into [] (comp (map str/trim) (remove str/blank?)) (str/split (str cell) #"\u2028")))

(defn- one-line
  [cell]
  (str/trim (str/replace (str cell) #"[\u2028\s]+" " ")))

(def ^:private amount-pattern
  #"(?:US)?[$€£]?\s*(\(?-?(?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d+)?)|[\u2012-\u2015\u2212-]+|(?i:n/?a\b)|(?i:nil|none)\b")

(defn- amounts
  "The amounts of a cell, in order: a dash is 0 and N/A is nil. Marks of notes
   behind a number are ignored. Empty when the cell has no amount."
  [cell]
  (->> (str/replace (one-line cell) #"(?<=[\d\u2012-\u2015\s-])\s*[(\[][\da-z*†‡,\s]{1,6}[)\]]" " ")
       (re-seq amount-pattern)
       (mapv (fn [[whole number]]
               (cond number (some-> (tables/parse-number (str/replace number "(" "")) double Math/round)
                     (re-matches #"(?i)n/?a" whole) nil
                     :else 0)))))

(defn- years
  "The fiscal years of a cell: \"2023\", \"Fiscal 2023\", \"2023 2022 2021\"."
  [cell]
  (let [s (one-line cell)]
    (when (< (count s) 80)
      (mapv parse-long (re-seq #"(?<![\d,$])20[0-3]\d(?![\d,])" s)))))

;;; ---------------------------------------------------------------------------
;;; Header
;;; ---------------------------------------------------------------------------

(def ^:private column-patterns
  "Column of the table by the words of its header, first match wins. Some
   companies add a second total without the change in pension value."
  [[:ignored #"\btotal\b.*\b(?:without|excluding|less|minus|net of)\b"]
   [:total #"^(?:sct )?total"]
   [:non-equity-incentive #"non\W*equity|incentive plan comp|incentive comp"]
   [:pension-change #"pension|deferred comp|non\W*qualified"]
   [:other #"all other|other (?:annual )?comp"]
   [:option-awards #"\boption|\bsars?\b|warrant"]
   [:stock-awards #"stock|share|\brsu|equity award|restricted|unit award|\bltip\b"]
   [:salary #"salary|base pay"]
   [:bonus #"bonus"]
   [:total #"\btotal\b"]
   [:year #"\byear\b|fiscal|period"]
   [:name #"name|principal|position|executive|officer"]])

(def ^:private amount-columns
  [:salary :bonus :stock-awards :option-awards :non-equity-incentive
   :pension-change :other :total])

(defn- header-words
  [header]
  (-> (one-line header) str/lower-case
      (str/replace #"\(.*?\)|[$*]" " ") (str/replace #"(\w)- (\w)" "$1-$2")
      (str/replace #"\s+" " ") str/trim
      ;; the title of the table, when it is a row of it
      (str/replace #"^(?:20\d\d )?summary compensation table ?" "")))

(defn- column-kind
  [words]
  (some (fn [[k re]] (when (re-find re words) k)) column-patterns))

(defn- header-at
  "The words above each grid position: the cells of the header rows that cover
   it, put together from top to bottom."
  [header-rows width]
  (mapv (fn [p]
          (header-words
           (str/join " " (for [{:keys [cells spans]} header-rows
                               [start end] spans
                               :when (and (<= start p) (< p end))]
                           (get cells start "")))))
        (range width)))

(defn- header-columns
  "The columns of a header, left to right: {:kind :start :end}, a column being
   a run of grid positions with the same words above them. Of several totals
   (\"Total Cash Compensation\", \"Total Without Change in Pension Value\") only
   the plain one keeps its kind."
  [words]
  (let [cols (->> (map-indexed vector words)
                  (partition-by second)
                  (keep (fn [run]
                          (let [[start w] (first run)]
                            (when-let [k (column-kind w)]
                              {:kind k :words w :start start :end (inc (long (first (last run))))})))))
        totals (filter #(= :total (:kind %)) cols)
        total (or (first (filter #(re-matches #"(?:sct )?total(?: comp\w*)?[\s\d,]*" (:words %)) totals))
                  (last totals))]
    (mapv #(if (and (= :total (:kind %)) (not= % total)) (assoc % :kind :ignored) %) cols)))

(defn- data-row?
  "A row with a year and an amount, or with several years and amounts."
  [{:keys [cells]}]
  (boolean (and (some #(seq (years %)) cells)
                (some #(re-find #"\d{1,3},\d{3}|\$\s*\d|^\d{3,}$|^[$\s]*[\u2012-\u2015-]+$" (one-line %))
                      (remove #(seq (years %)) cells)))))

(defn- note-mark?
  [cell]
  (boolean (re-matches #"(?:[(\[][\da-z*†‡,\s]{1,6}[)\]]\s*)+|[*†‡]+" (one-line cell))))

(defn- table-rows
  [table]
  (->> (tables/layout-rows (tables/direct-rows (mark-lines table)))
       (mapv (fn [row]
               (update row :cells #(tables/merge-fragments
                                    (mapv (fn [c] (if (note-mark? c) "" c)) %)))))
       (filterv #(some (complement str/blank?) (:cells %)))))

(defn- name-line?
  "A row with one text, which is no part of a header: the name of the first
   executive on a line of its own above their first year."
  [{:keys [cells]}]
  (let [texts (remove str/blank? cells)
        words (header-words (first texts))]
    (and (= 1 (count texts))
         (not (str/blank? words))
         (not (re-find #"\bname\b|\bposition|\byear\b|compensation|salary|awards?\b" words)))))

(defn- parse-table
  "{:columns :rows :width} of a table with the columns of the Summary
   Compensation Table: a salary, a total or all other compensation, and one
   more amount. :rows are those below the header. A table without such a
   header has only :rows and :width."
  [table]
  (let [rows (table-rows table)
        [above body] (split-with (complement data-row?) rows)
        names (reverse (take-while name-line? (reverse above)))
        header (drop-last (count names) above)
        width (reduce max 0 (map (comp count :cells) rows))
        columns (header-columns (header-at header width))
        found (set (map :kind columns))]
    (when (seq body)
      (if (and (<= (count header) 12)
               (found :salary)
               (or (found :total) (found :other))
               (>= (count (filter found amount-columns)) 3))
        {:columns columns :rows (into (vec names) body) :width width}
        {:rows (vec rows) :width width}))))

;;; ---------------------------------------------------------------------------
;;; Rows
;;; ---------------------------------------------------------------------------

(defn- row-values
  "The amounts of a data row by column, one map per year of the row. A value
   belongs to the column whose header covers it; when the row has a value for
   every column, their order decides, since headers and values are not always
   on the same grid positions. Two columns of a kind (restricted stock and
   performance shares) are added."
  [columns {:keys [cells]} year-position n-years]
  (let [columns (filterv #(or (= :ignored (:kind %)) (some #{(:kind %)} amount-columns)) columns)
        values (for [[p cell] (map-indexed vector cells)
                     :when (> p year-position)
                     :let [vs (amounts cell)]
                     :when (seq vs)]
                 [p vs])
        placed (if (= (count values) (count columns))
                 (map (fn [c [_ vs]] [c vs]) columns values)
                 (->> (for [[p vs] values
                            :let [c (first (filter #(and (<= (:start %) p) (< p (:end %))) columns))]
                            :when c]
                        [c vs])
                      ;; an amount and its percentage under one header
                      (partition-by first)
                      (map first)))]
    (vec (for [i (range n-years)]
           (reduce (fn [m [{:keys [kind]} vs]]
                     (let [v (get vs i)]
                       (cond (= :ignored kind) m
                             (and v (get m kind)) (update m kind + v)
                             :else (update m kind #(or % v)))))
                   {} placed)))))

(defn- row-entries
  "The rows of the table that a <tr> holds, most often one:
   {:year :values :labels}."
  [columns row]
  (let [cells (:cells row)
        year-column (first (filter #(= :year (:kind %)) columns))
        year-position (or (first (keep-indexed
                                  (fn [i c] (when (and year-column (<= (:start year-column) i)
                                                       (< i (:end year-column)) (seq (years c)))
                                              i))
                                  cells))
                          (first (keep-indexed (fn [i c] (when (seq (years c)) i)) cells)))]
    (if (and year-position (data-row? row))
      (let [ys (years (nth cells year-position))
            values (row-values columns row year-position (count ys))
            labels (into [] (mapcat lines) (take year-position cells))]
        (map-indexed (fn [i [y v]] {:year y :values v :labels (if (zero? i) labels [])})
                     (map vector ys values)))
      [{:labels (into [] (mapcat lines) cells)}])))

(def ^:private title-word
  #"(?i)\b(?:chief|president|chair(?:man|woman|person)?|director|vice|executive|counsel|secretary|treasurer|c[a-z]o|former(?:ly)?|senior|interim|general|founder|co-founder|manager|managing|head|[es]?vp|principal|corporate|group|controller|partner|officer|chairman|acting|retired|technoking|co-chief|division|global)\b")

(defn- title?
  [label]
  (boolean (re-find title-word label)))

(defn- by-person
  "Entries in groups, one per executive. A year that the group already has
   begins the next one, and so does one that breaks the order of the years,
   unless nothing stands beside it (two parts of one year). Lines without
   amounts between two executives belong to the first, but the name of the
   second when the line of its first year has none."
  [entries]
  (let [steps (for [[a b] (partition 2 1 (filter :year entries))
                    ;; from one year to the next of an executive, not to the
                    ;; first year of another
                    :when (or (empty? (:labels b)) (title? (first (:labels b))))]
                (compare (:year b) (:year a)))
        falling? (>= (count (filter neg? steps)) (count (filter pos? steps)))]
    (loop [entries entries group [] groups []]
      (if-let [{:keys [year labels] :as e} (first entries)]
        (let [seen (keep :year group)
              between (vec (reverse (take-while (complement :year) (rseq group))))
              next? (and year (seq seen)
                         (if (= year (last seen))
                           (or (seq labels) (seq between))
                           (or (some #{year} seen)
                               (if falling? (> year (last seen)) (< year (last seen))))))]
          (if next?
            (let [own-name? (and (seq labels) (not (title? (first labels))))
                  name-at (when-not own-name?
                            (last (keep-indexed #(when-not (title? (str (first (:labels %2)))) %1) between)))
                  n (if name-at (- (count between) (long name-at)) 0)
                  cut (- (count group) n)]
              (recur (rest entries) (conj (subvec group cut) e) (conj groups (subvec group 0 cut))))
            (recur (rest entries) (conj group e) groups)))
        (conj groups group)))))

(defn- name-and-position
  "[name position] of the texts beside the years of one executive."
  [labels]
  (let [labels (->> labels
                    (map #(-> % (str/replace #"[(\[][\da-z*†‡,\s]{1,6}[)\]]|[*†‡]+" " ")
                              ;; a mark that only its style raises: "Doe7"
                              (str/replace #"(?<=\p{L}[.]?)\d{1,2}(?:,\s?\d{1,2})*(?=\s|,|$|\u2028)" "")
                              one-line (str/replace #"^[,;–—-]\s*|\s*[,;–—-]$" "")))
                    (remove #(or (str/blank? %) (re-matches #"[\d\W]+" %))))
        [names titles] (split-with #(not (re-find title-word %)) labels)
        text (str/join " " names)]
    (if (seq names)
      [(str/replace text #"[,;–—-]\s*$" "") (not-empty (str/join " " titles))]
      ;; name and title on one line
      (let [s (str/join " " titles)
            m (re-matcher title-word s)]
        (if (and (.find m) (pos? (.start m)))
          [(-> (subs s 0 (.start m)) (str/replace #"[\s,;:–—(-]+$" "") not-empty)
           (subs s (.start m))]
          [nil (not-empty s)])))))

(defn- adds-up?
  "Whether the parts sum to the total, give or take a dollar of rounding for
   each; nil without a total."
  [values]
  (when-let [total (:total values)]
    (let [parts (keep values (butlast amount-columns))]
      (<= (Math/abs (- (long total) (long (reduce + parts)))) (count parts)))))

(def ^:private columns
  (into [:name :position :year] (conj amount-columns :adds-up?)))

(defn- person-rows
  [entries]
  (let [[person position] (name-and-position (mapcat :labels entries))]
    (for [{:keys [year values]} entries
          ;; the pay ratio, in some filings a line of the table
          :when (and year (not (re-find #"(?i)median\b.*\bemployee" (str person " " position))))]
      (assoc values :name person :position position :year year :adds-up? (adds-up? values)))))

(defn- rows->dataset
  [rows]
  (ds/new-dataset (map #(ds/new-column % (mapv % rows)) columns)))

(defn- table-entries
  [{:keys [columns rows]}]
  (mapcat #(row-entries columns %) rows))

(defn- continuation
  "The entries of the tables that go on with table, which a page break cuts in
   pieces: the next ones with the same columns, or without a header and as
   wide as it, as long as their amounts add up and they are of the same years.
   The tables that follow in a proxy statement (grants of the year) can be as
   wide."
  [{:keys [columns width] :as table} following]
  (let [kinds (map :kind columns)
        same-year? (into #{} (keep :year) (table-entries table))]
    (->> (take 3 following)
         (map #(when (if (:columns %) (= kinds (map :kind (:columns %))) (= width (:width %)))
                 (table-entries (update % :columns (fn [c] (or c columns))))))
         (take-while (fn [entries]
                       (let [dated (filter :year entries)
                             checks (map (comp adds-up? :values) dated)]
                         (and (seq checks) (every? some? checks)
                              (every? (comp same-year? :year) dated)
                              (>= (count (filter true? checks)) (* 0.8 (count checks)))))))
         (apply concat))))

(defn summary-compensation
  "The Summary Compensation Table of an HTML document as a dataset (see
   executive-compensation), or nil when none is found. Of several tables with
   its columns (a \"realized pay\" table) the first with the most of them
   counts."
  [html]
  (when (text/html-content? html)
    (let [parsed (->> (sel/select (sel/tag :table) (text/parse-html html))
                      (into [] (keep parse-table)))
          score (fn [{:keys [columns]}] (count (filter (set (map :kind columns)) amount-columns)))
          best (reduce max 0 (map score parsed))
          [table & following] (drop-while #(not= best (score %)) parsed)]
      (when (pos? best)
        (let [found (->> (concat (table-entries table) (continuation table following))
                         by-person
                         (mapcat person-rows)
                         ;; a table shown twice
                         (reduce (fn [[seen out] r]
                                   (let [k (dissoc r :position :name)]
                                     (if (seen k) [seen out] [(conj seen k) (conj out r)])))
                                 [#{} []])
                         second)]
          (when (seq found) (rows->dataset found)))))))

(defn executive-compensation
  "The Summary Compensation Table of a filing (a proxy statement, or a 10-K
   with the pay of the executives in its Item 11) as a dataset, one row per
   executive and fiscal year in the order of the table; nil when the filing
   has none that can be read (funds have none, and tables set in plain text
   are not read).

   Columns, amounts in whole US dollars (the unit of the table):
     :name :position       as printed, without the marks of notes; the position
                           is that of the table, for all years
     :year                 fiscal year
     :salary :bonus :stock-awards :option-awards
     :non-equity-incentive non-equity incentive plan compensation
     :pension-change       change in pension value and nonqualified deferred
                           compensation earnings
     :other                all other compensation
     :total                as printed
     :adds-up?             whether the parts sum to :total, give or take a
                           dollar each; nil without a total. false is a slip
                           in the filing or a table read wrongly, so look at
                           the filing before using the row
   A dash in the table is 0; nil means that the table has no such column, an
   empty cell or N/A."
  [filing]
  (summary-compensation (filing/filing-html filing)))

;;; ---------------------------------------------------------------------------
;;; Pay versus performance
;;; ---------------------------------------------------------------------------

(def ^:private pay-columns
  "The columns of pay-versus-performance, with the concept of each amount
   (taxonomy ecd; the net income is a us-gaap or ifrs-full fact, the first
   of the concepts listed that the filing has)."
  [[:peo-total "PeoTotalCompAmt"]
   [:peo-actually-paid "PeoActuallyPaidCompAmt"]
   [:neo-average-total "NonPeoNeoAvgTotalCompAmt"]
   [:neo-average-actually-paid "NonPeoNeoAvgCompActuallyPaidAmt"]
   [:tsr "TotalShareholderRtnAmt"]
   [:peer-tsr "PeerGroupTotalShareholderRtnAmt"]
   [:net-income "NetIncomeLoss" "ProfitLoss" "IncomeLossFromContinuingOperations"]
   [:measure "CoSelectedMeasureAmt"]])

(defn- member-of
  "The member a fact has on an axis, both named without prefix
   (\"IndividualAxis\"), or nil."
  [fact axis]
  (some (fn [[k v]] (when (str/ends-with? k (str ":" axis)) v))
        (:dimensions fact)))

(defn- spaced
  "A name on one line, white space of any kind as one space, the no-break
   space included; nil stays nil."
  [s]
  (some-> s (str/replace #"[\s\u00a0]+" " ") str/trim))

(defn- member-words
  "The words run together in the name of a member: \"co:JamesM.BurkeMember\"
   -> \"James M. Burke\"."
  [member]
  (-> (str member)
      (str/replace #"^.*:" "")
      (str/replace #"Member$" "")
      (str/replace #"(?<=[a-z.])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])" " ")
      str/trim))

(defn- chief-names
  "The names a proxy statement gives its chief executives, as [{:member :end
   :name}]: :member when the name is tagged for one person on the axis of
   individuals, :end the end of the period it is stated for. Some filings name
   the other executives under the same concept, marked on the axis of
   categories; those are left out."
  [facts]
  (for [fact facts
        :let [category (member-of fact "ExecutiveCategoryAxis")]
        :when (and (= "PeoName" (:concept fact)) (:text fact)
                   (or (nil? category) (str/ends-with? category ":PeoMember")))]
    {:member (member-of fact "IndividualAxis") :end (:end fact) :name (spaced (:text fact))}))

(defn- chief-name
  "The name for one row. A person on the axis of individuals: the name tagged
   for that member, else one whose last word is part of the member's name
   (\"Mr. Foss\" for co:MrFossMember), else the words of the member's name.
   Without a person: the names stated for a period that ends within the year,
   else the name of the filing if it has only one."
  [names individual start end]
  (if individual
    (or (some #(when (= individual (:member %)) (:name %)) names)
        (let [member (str/lower-case individual)]
          (some (fn [{:keys [name]}]
                  (let [word (some-> (re-seq #"\p{L}{3,}" name) last str/lower-case)]
                    (when (and word (str/includes? member word)) name)))
                names))
        (member-words individual))
    (let [within (distinct (for [n names
                                 :when (and (:end n) (pos? (compare (:end n) start))
                                            (not (pos? (compare (:end n) end))))]
                             (:name n)))
          all (distinct (map :name names))]
      (cond
        (seq within) (str/join ", " within)
        (= 1 (count all)) (first all)))))

(defn- performance-rows
  "The rows of pay-versus-performance from the facts of a proxy statement. A
   company with several chief executives in the years of the table tags the
   pay of each under a member of the axis of individuals, for every year: a
   row per person and year, without those of a year the person was not paid
   in. A filing that states a pay both ways has it once."
  [facts]
  (let [measure-name (some #(when (= "CoSelectedMeasureName" (:concept %)) (spaced (:text %)))
                           facts)
        names (chief-names facts)]
    (for [[[start end] year] (->> facts
                                  (filter :start)
                                  (group-by (juxt :start :end))
                                  (sort-by (comp second key) #(compare %2 %1)))
          :when (some #(= "PeoTotalCompAmt" (:concept %)) year)
          :let [value (fn [concepts individual]
                        (some (fn [concept]
                                (some (fn [fact]
                                        (when (and (= concept (:concept fact))
                                                   (= individual (member-of fact "IndividualAxis"))
                                                   (every? #(str/ends-with? % ":IndividualAxis")
                                                           (keys (:dimensions fact))))
                                          (:val fact)))
                                      year))
                              concepts))
                individuals (distinct (for [fact year
                                            :when (= "PeoTotalCompAmt" (:concept fact))]
                                        (member-of fact "IndividualAxis")))
                rows (for [individual individuals]
                       (into {:start start :end end :individual individual
                              :peo (chief-name names individual start end)
                              :measure-name measure-name}
                             (for [[column & concepts] pay-columns]
                               [column (or (value concepts individual) (value concepts nil))])))
                paid? #(some-> (:peo-total %) double pos?)
                stated-twice? (fn [row]
                                (and (nil? (:individual row))
                                     (some #(and (:individual %) (= (:peo-total %) (:peo-total row)))
                                           rows)))]
          row rows
          :when (and (not (stated-twice? row))
                     (or (paid? row) (not-any? paid? rows)))]
      (dissoc row :individual))))

(defn pay-versus-performance
  "The pay-versus-performance table of a proxy statement as a dataset, one row
   per fiscal year, newest first: the pay of the chief executive and of the
   other named executives beside the return of the stock and the profit of
   the company. Proxy statements have this table since 2023 (for fiscal years
   that end after December 15, 2022), with up to five years in it, and tag it
   in XBRL; an empty dataset for a filing without the tags.

   Columns, pay in whole US dollars:
     :start :end        the fiscal year
     :peo               name of the chief executive (principal executive
                        officer), as the filing writes it; a year with two
                        of them has a row for each
     :peo-total         total of the Summary Compensation Table
     :peo-actually-paid \"compensation actually paid\": the total with stock
                        and option awards at their value of the year (what
                        was granted, plus the change in value of what was
                        outstanding)
     :neo-average-total :neo-average-actually-paid
                        the same for the other named executives, on average
     :tsr :peer-tsr     value at the end of the year of 100 dollars put into
                        the stock, and into the peer group, at the start of
                        the table's first year
     :net-income        of the company
     :measure-name :measure
                        the measure the company itself picked as the most
                        important one for its pay, and its value"
  [filing]
  (let [rows (performance-rows (ds/rows (instance/filing-facts filing) {:nil-missing? true}))]
    (cond-> (ds/->dataset (vec rows) {:dataset-name (str (:accessionNumber filing)
                                                         " pay versus performance")})
      (seq rows) (ds/select-columns [:start :end :peo :peo-total :peo-actually-paid
                                     :neo-average-total :neo-average-actually-paid
                                     :tsr :peer-tsr :net-income :measure-name :measure]))))

(defn parse-def14a
  "Parse a proxy statement into {:form :executive-compensation
   :pay-versus-performance}, see executive-compensation and
   pay-versus-performance."
  [filing]
  {:form (:form filing)
   :executive-compensation (executive-compensation filing)
   :pay-versus-performance (pay-versus-performance filing)})

(doseq [form-type ["DEF 14A" "DEFR14A"]]
  (defmethod filing/filing-obj form-type [filing]
    (parse-def14a filing)))
