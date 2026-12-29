(ns edgar.text-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [edgar.text :as text]
            [hickory.core :as hickory]))

(defn- parse [html] (hickory/as-hickory (hickory/parse html)))

(defn- text-of [& html] (text/html-text (parse (str/join html))))

(deftest paragraphs-test
  (testing "block elements are set off by a blank line"
    (is (= "Overview\n\nWe make widgets.\n\nWe sell them."
           (text-of "<h2>Overview</h2><p>We make widgets.</p><div>We sell them.</div>")
           (text-of "<div><div><b>Overview</b></div>\n\n<div><p>We make widgets.</p></div></div>We sell them.")))
    (is (= "First.\n\nSecond." (text-of "<ul><li>First.</li><li>Second.</li></ul>"))))
  (testing "text after the end of a block is a paragraph of its own"
    (is (= "One.\n\nTwo." (text-of "<div><p>One.</p>Two.</div>"))))
  (testing "blank paragraphs add nothing"
    (is (= "One.\n\nTwo." (text-of "<p>One.</p><p>&nbsp;</p><p></p><p>Two.</p>"))))
  (testing "a <br> is a line break, two in a row are a blank line"
    (is (= "One\ntwo" (text-of "<p>One<br>two</p>")))
    (is (= "One.\n\nTwo." (text-of "<p>One.<br>&nbsp;<br>\nTwo.</p>"))))
  (testing "a div set as inline does not break the sentence"
    (is (= "We sell widgets." (text-of "<div>We <div style=\"DISPLAY: inline\">sell</div> widgets.</div>")
           (text-of "<div>We <div style=\"display:inline; color:red\">sell</div> widgets.</div>"))))
  (testing "but an inline-block one does"
    (is (= "One\n\ntwo" (text-of "<div>One<div style=\"display:inline-block\">two</div></div>")))))

(deftest white-space-test
  (testing "white space in the source is a single space, blank lines included"
    (is (= "For sales, we make estimates."
           (text-of "<p>For sales,\n\n  we&nbsp;&nbsp;make\r\n\r\nestimates.</p>"))))
  (testing "but <pre> keeps its lines and columns"
    (is (= "Before.\n\nSales    100\nCosts     80\n\nNet       20\n\nAfter."
           (text-of "<p>Before.</p><pre>\nSales    100\nCosts     80\r\n\r\n<b>Net</b>       20\n</pre><p>After.</p>"))))
  (testing "nothing but white space is no text"
    (is (= "" (text-of "<p> &nbsp;\n</p>")))
    (is (= "" (text/join-pieces [])))))

(deftest page-tags-in-html-test
  (testing "WPS Resources 2003: the <PAGE> of a plain-text filing made into HTML goes, with the page number above it"
    (is (= "One plant.\n\nUpper Peninsula Power\n\nAnother plant."
           (text-of "<p>One plant.</p><p>-2-</p><p>&lt;PAGE&gt;</p><p>Upper Peninsula Power</p><p>Another plant.</p>")))
    (is (= "One plant.\n\nFinance" (text-of "<p>One plant.</p><p>&lt;PAGE&gt; 3</p><p>Finance</p>"))))
  (testing "a number elsewhere stays"
    (is (= "One plant.\n\n2\n\nFinance" (text-of "<p>One plant.</p><p>2</p><p>Finance</p>")))))

(deftest inline-elements-test
  (testing "inline elements do not split a word or detach punctuation"
    (is (= "Our first, best product."
           (text-of "<p><font size=4>O</font>ur <i>first</i>, best product.</p>"))))
  (testing "a space at either edge of the tag counts"
    (is (= "a b c d" (text-of "<p>a<b> b</b> <i>c </i>d</p>"))))
  (testing "raised letters belong to the word"
    (is (= "the 8th WidgetTM" (text-of "<p>the 8<sup>th</sup> Widget<sup>TM</sup></p>"))))
  (testing "raised numbers do not run into the text around them"
    (is (= "our 9 5/8% notes" (text-of "<p>our 9<sup>5</sup>/<sub>8</sub>% notes</p>")))
    (is (= "33 1/3% and 8 7/8% notes" (text-of "<p>33<font size=1>1/3</font>% and 8<font size=1>7</font>/<font size=1>8</font>% notes</p>")))
    (is (= "2001, 150,000 and 11/12/2008"
           (text-of "<p>200<b>1</b>, 15<b>0,000</b> and 1<b>1/12/2008</b></p>")))
    (is (= "Total 1,234 1" (text-of "<p>Total 1,234<sup>1</sup></p>")))
    (is (= "liabilities 2 and" (text-of "<p>liabilities<sup>2</sup> and</p>")))
    (is (= "1 Includes" (text-of "<p><sup>1</sup>Includes</p>")))
    (is (= "note 12" (text-of "<p>note<sup><b>1</b>2</sup></p>"))))
  (testing "a list mark at the start of a paragraph or cell gets a space"
    (is (= "• Sales grew.\n\n(1) Net.\n\na. First." (text-of "<div><span>•</span><span>Sales grew.</span></div>"
                                                             "<div><span>(1)</span><span>Net.</span></div>"
                                                             "<div><span>a.</span><span>First.</span></div>")))
    (is (= "2008 (a) Net" (text-of "<table><tr><td>2008</td><td><b>(a)</b>Net</td></tr></table>")))
    (is (= "1.5 million, not—ever" (text-of "<p><b>1.</b>5 million, not<b>—</b>ever</p>"))))
  (testing "lowered ones stay on a letter"
    (is (= "CO2 and H2O" (text-of "<p>CO<sub>2</sub> and H<sub>2</sub>O</p>")))))

(deftest tables-test
  (testing "cells are separated by a space, rows by a line break"
    (is (= "Before.\n\nYear 2008 2007\nNet sales 10 9\n\nAfter."
           (text-of "<p>Before.</p><table><tr><td>Year</td><td>2008</td><td>2007</td></tr>\n"
                    "<tr><td>Net sales</td><td></td><td>10</td><td>9</td></tr></table><p>After.</p>"))))
  (testing "paragraphs and <br> in a short cell do not split the row"
    (is (= "Year ended 2008\nNet sales 10"
           (text-of "<table><tr><td><p>Year<br>ended</p></td><td><p>2008</p><p></p></td></tr>"
                    "<tr><td><div>Net</div><div>sales</div></td><td><div>10</div></td></tr></table>"))))
  (let [prose (str/trim (str/join " " (repeat 20 "We make widgets.")))]
    (testing "a bullet stays with its text; the paragraphs of a long cell are kept"
      (is (= (str "\u2022 " prose "\n\nMore.")
             (text-of "<table><tr><td><p>&#149;</p></td><td><p>" prose "</p><p>More.</p></td></tr></table>"))))
    (testing "a row with prose is a paragraph"
      (is (= (str "Overview\n\n" prose "\n\nSales")
             (text-of "<table><tr><td>Overview</td></tr><tr><td>" prose "</td></tr><tr><td>Sales</td></tr></table>")))))
  (testing "a table that lays out the page keeps the paragraphs and rows within"
    (is (= "One.\n\nTwo.\n\nSales 10\nCosts 8\n\nThree."
           (text-of "<table><tr><td><p>One.</p><p>Two.</p><table><tr><td>Sales</td><td>10</td></tr>"
                    "<tr><td>Costs</td><td>8</td></tr></table><p>Three.</p></td></tr></table>")))))

(deftest characters-test
  (testing "references to Windows-1252 codes, and raw characters"
    (is (= "The Company’s “plan” – now — • ™ … €"
           (text-of "<p>The Company&#146;s &#147;plan&#148; &#150; now &#151; &#149; &#153; &#133; &#x80;</p>")
           (text-of "<p>The Company\u0092s \u0093plan\u0094 \u0096 now \u0097 \u0095 \u0099 \u0085 \u0080</p>"))))
  (testing "codes without a character stay"
    (is (= "a\u0081\u009Db" (text/decode-c1 "a\u0081\u009Db"))))
  (testing "other text is unchanged"
    (is (= "Café — $5" (text/decode-c1 "Café — $5")))))

(deftest hidden-content-test
  (is (= "One.\n\nTwo."
         (text-of "<p>One.</p><!-- Field: Page; Sequence: 5 --><style>p {}</style><script>x()</script><p>Two.</p>")))
  (testing "a comment does not split a word"
    (is (= "widgets" (text-of "<p>wid<!-- x -->gets</p>")))))

(deftest page-breaks-test
  (let [a "Interest rates fell for most of the year, so yields on our loans and leases decreased by 83 basis"
        ;; with the page headers: running-headers-test
        ps (fn [& parts] (text/join-pieces (text/pieces (parse (str/join (map #(str "<p>" % "</p>") parts))))))
        lines (fn [& parts] (str/join "\n\n" parts))]
    (testing "a sentence that runs over a page is put together, the page number follows it"
      (is (= (lines (str a " points in 2008.") "21" "Table of Contents" "Yields were 190 basis points.")
             (ps a "21" "Table of Contents" "points in 2008. Yields were 190 basis points.")))
      (is (= (lines (str a " points.") "F-21" "WIDGETS INC." "NOTES (continued)" "Next.")
             (ps a "F-21" "WIDGETS INC." "NOTES (continued)" "points." "Next.")))
      (is (= (lines (str a " points.") "Widgets Inc. | 2026 Form 10-K | 25" "Next.")
             (ps a "Widgets Inc. | 2026 Form 10-K | 25" "points." "Next."))))
    (testing "an abbreviation does not end the sentence"
      (is (= (lines (str a " points at Widgets Inc. Holdings in the U.S. Virgin Islands.") "21" "Next.")
             (ps a "21" "points at Widgets Inc. Holdings in the U.S. Virgin Islands. Next."))))
    (testing "a sentence over several pages"
      (is (= (lines (str a " points " a " points.") "21" "22" "Next.")
             (ps a "21" (str "points " a) "22" "points. Next."))))
    (testing "two page breaks in a row of paragraphs"
      (is (= (lines (str a " points.") "21" (str a " points.") "22")
             (ps a "21" (str "points. " a) "22" "points."))))
    (testing "a paragraph for every line or page, without a page number"
      (is (= (lines (str a " points in 2008. Yields fell.") "Next.")
             (ps a "points in 2008. Yields fell." "Next."))))
    (testing "after a word that ends no sentence, it may go on with a name or an amount"
      (let [a (str a " points at the")
            b "Company and at the banks that it acquired in the course of the year before that one."]
        (is (= (lines (str a " " b) "21" "WIDGETS INC.")
               (ps a "21" "WIDGETS INC." b)))
        (is (= (lines a "21" "WIDGETS INC." "NOTES TO THE CONSOLIDATED FINANCIAL STATEMENTS")
               (ps a "21" "WIDGETS INC." "NOTES TO THE CONSOLIDATED FINANCIAL STATEMENTS")))
        (is (= (lines a "21" (str "10.4 " b))
               (ps a "21" (str "10.4 " b))))))
    (testing "everything else stays where it is"
      (doseq [parts [[(str a " points.") "21" "Table of Contents" "Yields were 190 basis points."]
                     [a "21" "Yields were 190 basis points."]
                     [a "Overview" "points in 2008."]
                     [a "page 21"]
                     ["Loans and" "21" "leases"]
                     [(str a " points; and") "21" "lower rates."]
                     [a "21" "a. First."]
                     [a "21"]]]
        (is (= (apply lines parts) (apply ps parts)))))
    (testing "the last row of a table is no unfinished sentence"
      (let [table (str "<table>" (str/join (repeat 5 "<tr><td>Debt obligations</td><td>1,149</td></tr>")) "</table>")]
        (is (str/ends-with? (text-of table "<p>21</p><p>percentage of sales</p>")
                            "Debt obligations 1,149\n\n21\n\npercentage of sales"))))))

(deftest html-content-test
  (is (text/html-content? "<!DOCTYPE html><html><body></body></html>"))
  (is (text/html-content? "<HTML><BODY>x</BODY></HTML>"))
  (is (text/html-content? "<body><table></table></body>"))
  (testing "SGML plain-text filings carry <TABLE> tags but are not HTML"
    (is (not (text/html-content? "<TABLE>\n<CAPTION>\nITEM 1. BUSINESS"))))
  (is (not (text/html-content? "ITEM 1. Business")))
  (testing "a part of a page, without the <html> tag"
    (is (text/html-content? "<div><p>Item 1.</p><p>Business</p><p>Widgets.</p><p>More.</p></div>"))
    (is (not (text/html-content? "ITEM 1. BUSINESS\n<B>Widgets</B>\n<PAGE>\n")))
    (is (not (text/html-content? "<?xml version=\"1.0\"?><doc><p/><p/><p/><p/><p/><p/></doc>"))))
  (is (not (text/html-content? nil))))

(deftest plain-text-test
  (testing "neither HTML, with or without an <html> tag, nor XML"
    (is (text/plain-content? "<PAGE>\n<TABLE>\n<S> <C>\nSales 10\n</TABLE>"))
    (is (not-any? text/plain-content? ["<html><body>x</body></html>" "<P ALIGN=left>One.</P>" "one<br>two"
                                       "<?xml version=\"1.0\"?><ownershipDocument/>"])))
  (testing "SGML tags are left out, lines and other text in angle brackets stay"
    (is (= "ITEM 1. BUSINESS\n\nWidgets.\n 10\nSales   <5%>   10\n"
           (text/plain-text "ITEM 1. BUSINESS\r\n\r\nWidgets.\r\n<PAGE> 10\r\n<TABLE>\r\n<S>   <C>\r\nSales   <5%>   10\r\n</TABLE>\r\n"))))
  (testing "tables are left out as blocks; a tag alone does not count"
    (is (= "One.\n\nTwo.\n\nThree. <TABLE> Four."
           (text/remove-sgml-tables "One.\n<TABLE>\n1 2\n</TABLE>\nTwo.\n<table>3</table>\nThree. <TABLE> Four.")))
    (is (= "</TABLE> One." (text/remove-sgml-tables "</TABLE> One.")))))

(deftest plain-pages-test
  (let [first-half "The Group provides a broad range of products to large and mid-sized\ncorporations, governmental entities, nonprofit organizations and private banking"
        second-half "customers. It is one of the leading banks.\n\nNext paragraph."]
    (testing "the <PAGE> line goes, with the page number above it"
      (doseq [number ["      3" "  - 3 -" "   F-3" "  Page 3 of 30"]]
        (is (= "One plant.\n\nFinance One\n\nMore."
               (text/plain-pages (str "One plant.\n\n" number "\n<PAGE>\n\nFinance One\n\nMore.")))
            number))
      (is (= "One plant.\n\nFinance One" (text/plain-pages "One plant.\n   3\n<PAGE>\nFinance One")))
      (is (= "In 1998 the plants were\n      3\nMore." (text/plain-pages "In 1998 the plants were\n      3\nMore."))
          "a number away from a <PAGE> stays")
      (is (= "One plant.\n \nFinance One" (text/plain-pages "One plant.\n \n<PAGE>\n \nFinance One")))
      (is (= "No page here.\n\n\nNor here." (text/plain-pages "No page here.\n\n\nNor here."))))
    (testing "a paragraph that runs over a page is in one piece"
      (is (= (str first-half "\n" second-half)
             (text/plain-pages (str first-half "\n \n      2\n<PAGE>\n \n" second-half))))
      (is (= (str first-half "\n" second-half)
             (text/plain-pages (str first-half "\n<PAGE>\n" second-half)))))
    (testing "the page header follows it"
      (is (= (str first-half "\ncustomers. It is one of the leading banks.\n\n      WIDGETS, INC.\n   NOTES (CONTINUED)\n\nNext paragraph.")
             (text/plain-pages (str first-half "\n\n     F-24\n<PAGE>\n      WIDGETS, INC.\n\n   NOTES (CONTINUED)\n" second-half)))))
    (testing "a number on the <PAGE> line goes too"
      (is (= "One plant.\n\nMore." (text/plain-pages "One plant.\n\n<PAGE>   7\n\nMore.")))
      (is (= "One plant.\n\nMore." (text/plain-pages "One plant.\n\n    5\n<PAGE>   7\n\nMore."))))
    (testing "no paragraph runs on after a title, into a line in upper case or over a second paragraph"
      (doseq [s ["Selected consolidated financial statements\n\n  4\n<PAGE>\n\nconsolidated financial statements"
                 (str first-half "\n\n  4\n<PAGE>\n\nCustomers of the Group are large.")
                 (str first-half "\n\n  4\n<PAGE>\n\nThe accompanying notes are an integral part of these financial statements, which\n" second-half)]]
        (is (= (str/replace s "  4\n<PAGE>\n\n" "") (text/plain-pages s)))))))

(deftest pieces-test
  (testing "one entry per node, in document order"
    (let [tree (parse "<!DOCTYPE html><p>a<b>b</b></p><!-- c --><table><tr><td><br>d</td></tr></table>")
          nodes (tree-seq map? :content tree)
          pieces (text/pieces tree)]
      (is (= (count nodes) (count pieces)))
      (is (= [["a" "a"] ["b" "b"] ["d" "d"]]
             (keep (fn [[node [_ text]]] (when text [node text])) (map vector nodes pieces)))))))

(deftest parse-html-test
  (let [nested (fn [tag n] (str (str/join (repeat n (str "<" tag ">"))) "<p>One.</p><p>Two.</p>"))
        text-in (fn [tag n] (text/html-text (text/parse-html (nested tag n))))]
    (testing "a <PAGE> tag that is never closed does not hold the rest of the document"
      (let [tree (text/parse-html "<p>One.</p><page><p>Two.</p><page><p>Three.</p>")]
        (is (= [nil nil] (map :content (filter #(= :page (:tag %)) (tree-seq map? :content tree)))))
        (is (= "One.\n\nTwo.\n\nThree." (text/html-text tree)))))
    (testing "thousands of them, or of an inline element, are read"
      (is (= "One.\n\nTwo." (text-in "page" 5000) (text-in "font" 5000))))
    (testing "as far as it is not too deep, the tree is that of the parser"
      (let [html (nested "font" 50)]
        (is (= (parse html) (text/parse-html html)))))
    (testing "so are <div>s that hold nothing but another one, also with an inline element between them"
      (is (= "One.\n\nTwo." (text-in "div" 5000) (text-in "div><font" 2000))))
    (testing "and <div>s that are only closed at the end of the document"
      (let [html (fn [n] (str (str/join (for [i (range n)] (str "<div><div>Text " i ".</div><br>and<br>")))
                              "<div>End.</div>" (str/join (repeat n "</div>"))))]
        (is (= (str (str/join (for [i (range 1000)] (str "Text " i ".\n\nand\n\n"))) "End.")
               (text/html-text (text/parse-html (html 1000)))))))
    (testing "a deep <div> with text of its own at one end stays, and so does one that a link leads to or that begins a page"
      (let [deep (fn [html] (text/parse-html (str (str/join (repeat 110 "<div>")) html)))
            divs (fn [html] (count (filter #(= :div (:tag %)) (tree-seq map? :content (deep html)))))
            plain (divs "<div>One.</div>")]
        (is (= "One.\n\nTwo.\n\nThree." (text/html-text (deep "<div>One.<div><div>Two.</div></div>Three.</div>"))))
        (is (= "One. Two. Three." (text/html-text (deep "<div>One. <div style=\"display:inline\">Two.</div> Three.</div>"))))
        (is (= "One.\n\nTwo." (text/html-text (deep "One.<div><div style=\"display: inline\">Two.</div></div>"))))
        (is (= plain (divs "<div><div>One.</div></div>")))
        (is (= (inc plain)
               (divs "<div id=\"item1\"><div>One.</div></div>")
               (divs "<div style=\"page-break-before: always\"><div>One.</div></div>")))))
    (testing "block elements nested too deeply are a failure that can be caught"
      (is (= "One.\n\nTwo." (text-in "blockquote" 200)))
      (is (= :edgar.text/nested-too-deeply
             (try (text-in "blockquote" 2000) (catch clojure.lang.ExceptionInfo e (:type (ex-data e)))))))))

(deftest running-headers-test
  (let [page (fn [n & header] (str "<p>" n "</p><p><a href=\"#toc\">Table of Contents</a></p>"
                                   (str/join (map #(str "<p>" % "</p>") header))))
        section (fn [title n] (str "<p><b>" title "</b></p><p>Segment " n " makes widgets in three plants and sells them in many countries.</p>"))
        pieces (fn [& html] (text/pieces (parse (str/join html))))
        doc (pieces (section "Overview" 1)
                    (page 1 "Widgets, Inc." "2009 Form 10-K")
                    (section "Net sales" 2)
                    (section "Costs" 3)
                    (section "Net sales" 4)
                    (page 2 "Widgets, Inc." "2009 Form 10-K")
                    (section "Costs" 5)
                    (page 3 "Widgets, Inc." "2009 Form 10-K")
                    (section "Net sales" 6)
                    "<p>Widgets, Inc.</p>"
                    (section "Outlook" 7)
                    (page 4 "Widgets, Inc." "2009 Form 10-K")
                    (section "Net sales" 8))
        headers (text/running-headers doc)]
    (testing "what is repeated next to the page numbers is a header, a repeated title is none"
      (is (= {:keys #{"Widgets, Inc." "0 Form 10-K"} :rules? false} headers)))
    (testing "the text is without the headers and the links to the contents; page numbers stay"
      (let [text (text/join-pieces doc headers)]
        (is (not (re-find #"Table of Contents|Form 10-K" text)))
        (is (= 8 (count (re-seq #"Net sales|Costs|Outlook|Overview" text))))
        (is (= ["1" "2" "3" "4"] (re-seq #"(?m)^\d$" text)))
        (testing "a paragraph with the text of a header stays where no page ends"
          (is (= 1 (count (re-seq #"Widgets, Inc\." text)))))))
    (testing "without headers the text is as it was"
      (is (= 4 (count (re-seq #"Table of Contents" (text/join-pieces doc))))))
    (testing "a title next to a single page number is no header"
      (is (= #{} (:keys (text/running-headers (pieces (section "Overview" 1) (page 1) (section "Net sales" 2)))))))))

(deftest html-page-breaks-test
  (let [body (fn [n] (str "<p>Segment " n " makes widgets in three plants and sells them in many countries.</p>"))
        doc (fn [break] (str/join (for [n (range 1 7)] (str break "<p>Widgets, Inc.</p><p>Notes</p>" (body n)))))
        text #(text/html-text (parse %))]
    (testing "a page break of the HTML shows a header that has no page number next to it"
      (is (= (str/join "\n\n" (for [n (range 1 7)] (str "Segment " n " makes widgets in three plants and sells them in many countries.")))
             (text (doc "<div style=\"page-break-before: always\"></div>"))
             (text (doc "<page>")))))
    (testing "a rule is a page break when the rules of the document stand at its page numbers"
      (is (not (re-find #"Widgets" (text (doc "<p>- 3 -</p><hr>")))))
      (is (= 6 (count (re-seq #"Widgets, Inc\." (text (doc "<hr>")))))))
    (testing "without a page break of any kind, what is repeated stays"
      (is (= 6 (count (re-seq #"Widgets, Inc\." (text (doc ""))))))))
  (testing "\"21 of 30\" is a page number, which stays"
    (let [page (fn [n] (str "<p>Segment " n " makes widgets in three plants and sells them.</p><p>" n " of 30</p><p>Widgets, Inc.</p>"))]
      (is (= ["1 of 30" "2 of 30" "3 of 30" "4 of 30"]
             (re-seq #"\d of 30" (text/html-text (parse (str/join (map page (range 1 5)))))))))))

(deftest plain-headers-test
  (let [page (fn [n & lines] (str "Segment " n " makes widgets in three plants.\n\n"
                                  (str/join "\n" lines)
                                  "\n\n        - " n " -\n<PAGE>\n"
                                  "                 WIDGETS, INC.\n      NOTES TO FINANCIAL STATEMENTS (CONTINUED)\n\n"))
        doc (str "WIDGETS, INC.\n\n" (str/join (map #(page % (str "Its sales were " % " million.")) (range 1 6))) "The end.")
        headers (text/plain-headers doc)]
    (testing "the lines that are repeated next to the <PAGE> lines are the headers"
      (is (= #{"WIDGETS, INC." "NOTES TO FINANCIAL STATEMENTS (CONTINUED)"} headers))
      (is (nil? (text/plain-headers "No pages.\n\nWIDGETS, INC.\n"))))
    (testing "they are left out at the page breaks, and stay elsewhere"
      (let [text (text/without-plain-headers doc)]
        (is (= 1 (count (re-seq #"WIDGETS, INC\." text))))
        (is (not (re-find #"NOTES TO" text)))
        (is (= 5 (count (re-seq #"<PAGE>" text)) (count (re-seq #"Its sales" text))))
        (is (not (re-find #"\n\n\n" text)))))
    (testing "the text of a part of the filing is without them, given those of all of it"
      (let [part (subs doc (str/index-of doc "Segment 2") (str/index-of doc "Segment 4"))]
        (is (= (str "Segment 2 makes widgets in three plants.\n\nIts sales were 2 million.\n\n"
                    "Segment 3 makes widgets in three plants.\n\nIts sales were 3 million.")
               (text/plain-body part headers)))
        (is (re-find #"WIDGETS, INC\." (text/plain-body part)))))
    (testing "a line with a tag is no header"
      (is (= #{} (text/plain-headers (str/join (map #(str "Text of page " % " of them.\n\n<PAGE>\n<TABLE>\n<S> <C>\nSales 1\n</TABLE>\n\n") (range 6)))))))))
