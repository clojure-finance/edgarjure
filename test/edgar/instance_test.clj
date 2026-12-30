(ns edgar.instance-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [edgar.filing :as filing]
            [edgar.instance :as instance]
            [tech.v3.dataset :as ds]))

(def ^:private apple-instance
  ;; Apple's 10-K for fiscal 2026 (0000320193-26-000026): the instance the SEC
  ;; extracted, cut down to a dozen concepts with their contexts and units
  (delay (slurp (io/resource "fixtures/aapl_10k_instance.xml"))))

(defn- facts-of [facts concept]
  (filter #(= concept (:concept %)) facts))

(deftest real-instance-test
  (let [facts (instance/parse @apple-instance)
        revenue (facts-of facts "RevenueFromContractWithCustomerExcludingAssessedTax")
        year? #(= ["2025-09-28" "2026-09-26"] [(:start %) (:end %)])
        by-member (fn [axis]
                    (into {} (for [f revenue :when (and (year? f) (get (:dimensions f) axis))]
                               [(get (:dimensions f) axis) (:val f)])))]
    (testing "a value of the whole company has no dimensions"
      (is (= [478834000000 416161000000 391035000000]
             (map :val (filter (comp empty? :dimensions) revenue))))
      (is (= {:taxonomy "us-gaap" :concept "Assets" :dimensions {} :unit "USD" :start nil
              :end "2026-09-26" :val 404548000000 :text nil :decimals -6}
             (first (facts-of facts "Assets")))))
    (testing "the same concept along an axis, members under the filing's own names"
      (is (= {"aapl:IPhoneMember" 254098000000 "aapl:MacMember" 37929000000
              "aapl:IPadMember" 27929000000 "aapl:WearablesHomeandAccessoriesMember" 35577000000
              "us-gaap:ProductMember" 355533000000 "us-gaap:ServiceMember" 123301000000}
             (by-member "srt:ProductOrServiceAxis")))
      (is (= 478834000000
             (reduce + (vals (select-keys (by-member "srt:ProductOrServiceAxis")
                                          ["us-gaap:ProductMember" "us-gaap:ServiceMember"])))
             (reduce + (vals (by-member "us-gaap:StatementBusinessSegmentsAxis")))
             (reduce + (vals (by-member "srt:StatementGeographicalAxis"))))
          "products and services, the segments and the countries each add up to the total")
      (is (= {"srt:ConsolidationItemsAxis" "us-gaap:OperatingSegmentsMember"
              "us-gaap:StatementBusinessSegmentsAxis" "aapl:AmericasSegmentMember"}
             (:dimensions (first (filter #(= 198083000000 (:val %)) revenue))))
          "a fact can have a member on several axes"))
    (testing "the member of a typed axis is its value"
      (is (= [["2026-09-27" 0.65] ["2027-09-26" 0.22] ["2028-10-01" 0.11] ["2029-09-30" 0.02]]
             (for [f (facts-of facts "RevenueRemainingPerformanceObligationPercentage")]
               [(first (vals (:dimensions f))) (:val f)]))))
    (testing "units as e/facts spells them, the company's own included"
      (is (= #{nil "USD" "shares" "USD/shares" "pure" "Customer" "Vendor"} (set (map :unit facts))))
      (is (= [9.01 7.49 6.11] (map :val (facts-of facts "EarningsPerShareBasic"))))
      (is (= [2 2] (map :decimals (take 2 (facts-of facts "EarningsPerShareBasic"))))))
    (testing "the company's own concepts carry its prefix"
      (is (= #{"us-gaap" "dei" "aapl"} (set (map :taxonomy facts))))
      (is (= [287000000 294000000]
             (map :val (facts-of facts "HedgeAccountingAdjustmentsRelatedToLongTermDebt")))))
    (testing "the cover page: text facts, and an instant"
      (is (= ["Apple Inc."] (map :text (facts-of facts "EntityRegistrantName"))))
      (is (= [[nil "2026-10-23" 14532182000 "shares"]]
             (map (juxt :start :end :val :unit) (facts-of facts "EntityCommonStockSharesOutstanding")))))
    (testing "facts without a value are left out, text blocks only on request"
      (is (every? #(or (:val %) (:text %)) facts))
      (is (= 2 (count (re-seq #"xsi:nil=\"true\"" @apple-instance))))
      (is (not-any? #(re-find #"TextBlock$" (:concept %)) facts))
      (let [with-blocks (instance/parse @apple-instance :text-blocks? true)]
        (is (= (inc (count facts)) (count with-blocks)))
        (is (re-find #"^The Audit Committee assists the Board"
                     (:text (first (filter #(re-find #"TextBlock$" (:concept %)) with-blocks)))))))))

(defn- xbrl
  "An instance around the given entries, with the usual namespaces."
  [& entries]
  (str "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
       "<xbrli:xbrl xmlns:xbrli=\"http://www.xbrl.org/2003/instance\""
       " xmlns:link=\"http://www.xbrl.org/2003/linkbase\""
       " xmlns:xlink=\"http://www.w3.org/1999/xlink\""
       " xmlns:xbrldi=\"http://xbrl.org/2006/xbrldi\""
       " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\""
       " xmlns:iso4217=\"http://www.xbrl.org/2003/iso4217\""
       " xmlns:us-gaap=\"http://fasb.org/us-gaap/2009-01-31\""
       " xmlns:co=\"http://example.com/20091231\">"
       (apply str entries)
       "</xbrli:xbrl>"))

(def ^:private year-context
  (str "<xbrli:context id=\"FY\"><xbrli:entity><xbrli:identifier scheme=\"http://www.sec.gov/CIK\">"
       "0000000001</xbrli:identifier></xbrli:entity><xbrli:period><xbrli:startDate>2009-01-01"
       "</xbrli:startDate><xbrli:endDate>2009-12-31</xbrli:endDate></xbrli:period></xbrli:context>"))

(def ^:private usd-unit
  "<xbrli:unit id=\"USD\"><xbrli:measure>iso4217:USD</xbrli:measure></xbrli:unit>")

(deftest older-layouts-test
  (testing "prefixed elements, members under <scenario>, contexts after the facts"
    (is (= [{:taxonomy "us-gaap" :concept "Revenues" :dimensions {"us-gaap:StatementBusinessSegmentsAxis" "co:EuropeMember"}
             :unit "USD" :start "2009-01-01" :end "2009-12-31" :val 1200 :text nil :decimals -3}]
           (instance/parse
            (xbrl "<link:schemaRef xlink:type=\"simple\" xlink:href=\"co-20091231.xsd\"/>"
                  "<us-gaap:Revenues contextRef=\"EU\" unitRef=\"USD\" decimals=\"-3\">1200</us-gaap:Revenues>"
                  usd-unit
                  "<xbrli:context id=\"EU\"><xbrli:entity><xbrli:identifier scheme=\"http://www.sec.gov/CIK\">"
                  "0000000001</xbrli:identifier></xbrli:entity><xbrli:period><xbrli:startDate>"
                  " 2009-01-01 </xbrli:startDate><xbrli:endDate>2009-12-31T00:00:00</xbrli:endDate></xbrli:period>"
                  "<xbrli:scenario><xbrldi:explicitMember dimension=\"us-gaap:StatementBusinessSegmentsAxis\">"
                  "co:EuropeMember</xbrldi:explicitMember></xbrli:scenario></xbrli:context>")))))
  (testing "a unit with a numerator and a denominator, numbers with a fraction or a sign"
    (is (= [["USD/shares" 1.25 2] ["USD" -5.0E7 nil] ["USD" 1.5E20 -18]]
           (map (juxt :unit :val :decimals)
                (instance/parse
                 (xbrl year-context usd-unit
                       "<xbrli:unit id=\"EPS\"><xbrli:divide><xbrli:unitNumerator><xbrli:measure>iso4217:USD"
                       "</xbrli:measure></xbrli:unitNumerator><xbrli:unitDenominator><xbrli:measure>"
                       "xbrli:shares</xbrli:measure></xbrli:unitDenominator></xbrli:divide></xbrli:unit>"
                       "<us-gaap:EarningsPerShareBasic contextRef=\"FY\" unitRef=\"EPS\" decimals=\"2\">1.25"
                       "</us-gaap:EarningsPerShareBasic>"
                       "<us-gaap:NetIncomeLoss contextRef=\"FY\" unitRef=\"USD\" decimals=\"INF\">-5.0E7"
                       "</us-gaap:NetIncomeLoss>"
                       "<us-gaap:Assets contextRef=\"FY\" unitRef=\"USD\" decimals=\"-18\">150000000000000000000"
                       "</us-gaap:Assets>"))))))
  (testing "a figure stated several times is one fact, the most exact one"
    (is (= [[1234567 0] [5 nil]]
           (map (juxt :val :decimals)
                (instance/parse
                 (xbrl year-context usd-unit
                       "<us-gaap:Revenues contextRef=\"FY\" unitRef=\"USD\" decimals=\"-3\">1235000</us-gaap:Revenues>"
                       "<us-gaap:CostOfRevenue contextRef=\"FY\" unitRef=\"USD\" decimals=\"INF\">5</us-gaap:CostOfRevenue>"
                       "<us-gaap:Revenues contextRef=\"FY\" unitRef=\"USD\" decimals=\"0\">1234567</us-gaap:Revenues>"
                       "<us-gaap:Revenues contextRef=\"FY\" unitRef=\"USD\" decimals=\"-6\">1000000</us-gaap:Revenues>"
                       "<us-gaap:CostOfRevenue contextRef=\"FY\" unitRef=\"USD\" decimals=\"-3\">0</us-gaap:CostOfRevenue>"))))))
  (testing "footnotes and elements that are no facts are passed over; a text block is HTML"
    (let [doc (xbrl year-context
                    "<co:PolicyTextBlock contextRef=\"FY\">&lt;p&gt;We sell &lt;b&gt;things&lt;/b&gt;.&lt;/p&gt;</co:PolicyTextBlock>"
                    "<co:Mystery>no context</co:Mystery>"
                    "<link:footnoteLink xlink:type=\"extended\"><link:footnote xlink:type=\"resource\">"
                    "A <b xmlns=\"http://www.w3.org/1999/xhtml\">note</b></link:footnote></link:footnoteLink>"
                    "<co:Motto contextRef=\"FY\">  Onwards  </co:Motto>")]
      (is (= [["Motto" "Onwards"]] (map (juxt :concept :text) (instance/parse doc))))
      (is (= [["PolicyTextBlock" "<p>We sell <b>things</b>.</p>"] ["Motto" "Onwards"]]
             (map (juxt :concept :text) (instance/parse doc :text-blocks? true))))))
  (testing "a document type declaration is refused: filings are third-party documents"
    (is (thrown? Exception
                 (instance/parse (str "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/hostname\">]>"
                                      "<xbrl xmlns=\"http://www.xbrl.org/2003/instance\"><a contextRef=\"c\">&e;</a></xbrl>"))))))

(deftest filing-facts-test
  (let [f {:cik "0000320193" :accessionNumber "0000320193-26-000026"}
        fetched (atom [])
        facts (fn [docs & opts]
                (with-redefs [filing/filing-xbrl-docs (fn [_] docs)
                              filing/filing-document (fn [_ doc-name & _]
                                                       (swap! fetched conj doc-name)
                                                       @apple-instance)]
                  (apply instance/filing-facts f opts)))
        inline [{:name "aapl-20260926.xsd" :type "EX-101.SCH"}
                {:name "aapl-20260926_lab.xml" :type "EX-101.LAB"}
                {:name "aapl-20260926_htm.xml" :type "XML"}]
        rows #(ds/rows % {:nil-missing? true})]
    (testing "the instance the SEC extracts from an inline filing, as a dataset"
      (let [d (facts inline)]
        (is (= ["aapl-20260926_htm.xml"] @fetched))
        (is (= [:taxonomy :concept :dimensions :unit :start :end :val :text :decimals]
               (ds/column-names d)))
        (is (= 73 (ds/row-count d)))))
    (testing "the instance exhibit of a filing before inline XBRL"
      (reset! fetched [])
      (facts [{:name "aapl-20120929.xml" :type "EX-101.INS"}
              {:name "aapl-20120929_lab.xml" :type "EX-101.LAB"}])
      (is (= ["aapl-20120929.xml"] @fetched)))
    (testing "a filing without XBRL gives an empty dataset and fetches nothing"
      (reset! fetched [])
      (is (zero? (ds/row-count (facts []))))
      (is (zero? (ds/row-count (facts [{:name "x.xsd" :type "EX-101.SCH"}]))))
      (is (empty? @fetched)))
    (testing ":concept, one or several"
      (is (= #{"Assets"} (set (map :concept (rows (facts inline :concept "Assets"))))))
      (is (= 5 (ds/row-count (facts inline :concept ["Assets" "EarningsPerShareBasic"])))))
    (testing ":dimensions? false gives the values of the whole company, true the others"
      (let [whole (rows (facts inline :dimensions? false))
            parts (rows (facts inline :dimensions? true))]
        (is (every? (comp empty? :dimensions) whole))
        (is (every? (comp seq :dimensions) parts))
        (is (= 73 (+ (count whole) (count parts))))))
    (testing ":axis, with or without prefix"
      (let [segments (rows (facts inline :axis "StatementBusinessSegmentsAxis"))]
        (is (= 15 (count segments)) "five segments, three years")
        (is (= segments (rows (facts inline :axis "us-gaap:StatementBusinessSegmentsAxis"))))
        (is (= #{"aapl:AmericasSegmentMember" "aapl:EuropeSegmentMember" "aapl:GreaterChinaSegmentMember"
                 "aapl:JapanSegmentMember" "aapl:RestOfAsiaPacificSegmentMember"}
               (set (map #(get (:dimensions %) "us-gaap:StatementBusinessSegmentsAxis") segments)))))
      (is (= 33 (ds/row-count (facts inline :axis ["StatementBusinessSegmentsAxis" "ProductOrServiceAxis"
                                                   "NoSuchAxis"])))
          "15 by segment and 18 by product or service"))
    (testing ":text-blocks? gives the notes as readable text"
      (is (= ["The Audit Committee assists the Board in the oversight and monitoring of cybersecurity matters."]
             (->> (rows (facts inline :text-blocks? true))
                  (filter #(re-find #"TextBlock$" (:concept %)))
                  (map :text)))))))
