(ns edgar.funds-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [edgar.core :as core]
            [edgar.funds :as funds]))

;;; Both responses are cut down from real ones: company_tickers_mf.json and the
;;; Atom feed of the EDGAR company browser.

(def ^:private tickers
  {:fields ["cik" "seriesId" "classId" "symbol"]
   :data [[2110 "S000009184" "C000024954" "LACAX"]
          [36405 "S000002839" "C000007773" "VFINX"]
          [36405 "S000002839" "C000092055" "VOO"]]})

(defn- entry [form accession date]
  (str "<entry><category label=\"form type\" scheme=\"https://www.sec.gov/\" term=\"" form "\" />"
       "<content type=\"text/xml\"><accession-number>" accession "</accession-number>"
       "<filing-date>" date "</filing-date><filing-type>" form "</filing-type></content></entry>"))

(defn- feed [& entries]
  (str "<?xml version=\"1.0\" encoding=\"ISO-8859-1\" ?><feed xmlns=\"http://www.w3.org/2005/Atom\">"
       "<company-info><cik>0000036405</cik><conformed-name>VANGUARD INDEX FUNDS</conformed-name></company-info>"
       (str/join entries) "</feed>"))

(use-fixtures :each (fn [f] (core/clear-cache!) (f) (core/clear-cache!)))

(defn- stub
  "Answers the ticker file, and the pages of the feed by their :start; the
   URLs asked for go to urls."
  [urls pages]
  (fn [url & _]
    (swap! urls conj url)
    (if (str/ends-with? url "company_tickers_mf.json")
      tickers
      (get pages (parse-long (second (re-find #"start=(\d+)" url)))))))

(deftest fund-test
  (with-redefs [core/edgar-get (stub (atom []) {})]
    (let [classes [{:class-id "C000007773" :ticker "VFINX"} {:class-id "C000092055" :ticker "VOO"}]
          voo {:cik "0000036405" :series-id "S000002839" :class-id "C000092055" :ticker "VOO"
               :classes classes}]
      (is (= voo (funds/fund "voo") (funds/fund " VOO ") (funds/fund "C000092055")))
      (is (= (assoc voo :class-id nil :ticker nil) (funds/fund "S000002839")))
      (is (nil? (funds/fund "AAPL"))))))

(deftest fund-filings-test
  (let [urls (atom [])
        page-1 (apply feed
                      (entry "NPORT-P/A" "0000036405-26-000700" "2026-12-01")
                      (entry "NPORT-P" "0000036405-26-000657" "2026-11-27")
                      (entry "NPORT-P" "0000036405-26-000657" "2026-11-27")
                      (for [i (range 97)] (entry "NPORT-P" (format "0000036405-26-%06d" i) "2026-08-28")))
        page-2 (feed (entry "NPORT-P" "0001752724-19-000001" "2019-11-27"))]
    (with-redefs [core/edgar-get (stub urls {0 page-1 100 page-2})]
      (testing "filing maps, without the entries that the browser repeats"
        (is (= {:cik "0000036405" :companyName "VANGUARD INDEX FUNDS" :series-id "S000002839"
                :form "NPORT-P" :accessionNumber "0000036405-26-000657" :filingDate "2026-11-27"}
               (first (funds/fund-filings "VOO" :form "NPORT-P"))))
        (is (= 1 (count (filter #{"https://www.sec.gov/cgi-bin/browse-edgar?action=getcompany&CIK=S000002839&type=NPORT-P&owner=include&count=100&start=0&output=atom"}
                                @urls)))))
      (testing "the second page is asked for only when needed"
        (is (not-any? #(str/includes? % "start=100") @urls))
        (is (= 99 (count (funds/fund-filings "S000002839" :form "NPORT-P"))))
        (is (some #(str/includes? % "start=100") @urls)))
      (testing "options"
        (is (= ["NPORT-P/A" "NPORT-P"]
               (map :form (funds/fund-filings "VOO" :form "NPORT-P" :include-amends? true :limit 2))))
        (is (= ["0000036405-26-000700"]
               (map :accessionNumber (funds/fund-filings "VOO" :form "NPORT-P/A"))))
        (is (= ["2026-11-27"] (map :filingDate (funds/fund-filings "VOO" :start-date "2026-09-01"))))
        (is (= ["2019-11-27"] (map :filingDate (funds/fund-filings "VOO" :end-date "2020-01-01")))))
      (testing "an unknown fund throws"
        (is (= :edgar.company/unknown-ticker
               (try (funds/fund-filings "NOPE") nil
                    (catch clojure.lang.ExceptionInfo ex (:type (ex-data ex))))))))))
