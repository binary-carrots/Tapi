(ns it.webkit
  "WebKitGTK and JavaScriptCore against the real libraries: a web view in a
  window loads HTML, says so through load-changed, runs JavaScript and
  answers a JavaScriptCore value, and asks decide-policy about leaving the
  page. Needs a display, and no network:

      jolt -A:dev run -m it.webkit"
  (:require [jolt.ffi :as ffi]
            [tapi.ownership :as own]
            [gtk.window :as window]
            [javascriptcore.value :as js-value]
            [webkit.navigation-action :as navigation-action]
            [webkit.navigation-policy-decision :as navigation-policy-decision]
            [webkit.policy-decision :as policy-decision]
            [webkit.settings :as settings]
            [webkit.uri-request :as uri-request]
            [webkit.web-view :as web-view]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn main-iteration "g_main_context_iteration" [:pointer :int] :int)

(defn spin-until
  "Runs the default main context until (pred) or ~10 s pass: a web view
  starts processes of its own."
  [pred]
  (loop [n 0]
    (cond (pred) true
          (> n 1000) false
          :else (do (while (pos? (main-iteration 0 0)))
                    (Thread/sleep 10)
                    (recur (inc n))))))

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(gtk-init)
(own/claim-main-thread!)

(def view (web-view/new))
(def events (atom []))
(def decisions (atom []))

(web-view/connect-load-changed! view (fn [_ event] (swap! events conj event)))
(web-view/connect-decide-policy! view
  (fn [_ decision decision-type]
    (if (= :navigation-action decision-type)
      (let [action (navigation-policy-decision/navigation-action decision)
            uri    (uri-request/uri (navigation-action/request action))]
        (swap! decisions conj [(navigation-action/navigation-type action) uri])
        (if (= uri "https://tapi.invalid/elsewhere")
          (do (policy-decision/ignore! decision) true)
          false))
      false)))

(def win (doto (window/new) (window/set-child! view) (window/set-default-size! 400 300) (window/present!)))

(check "a web view's settings are a handle of their class"
       (settings/enable-javascript? (web-view/settings view)))

(web-view/load-html! view "<html><head><title>Hello</title></head><body><p id=p>Tapi</p></body></html>"
                     "https://tapi.invalid/page")
(check "load-changed reports each stage, as enum keywords"
       (spin-until #(= :finished (last @events))) @events)
(check "the page is there" (= "Hello" (web-view/title view)) (web-view/title view))
(check "decide-policy saw the load, its type and address"
       (some #{[:other "https://tapi.invalid/page"]} @decisions) @decisions)

(let [result (promise)]
  (web-view/evaluate-javascript! view "document.getElementById('p').textContent + ' ' + (6 * 7)"
                                 -1 nil nil
                                 (fn [v r] (deliver result (try (web-view/evaluate-javascript-finish v r)
                                                                 (catch Exception e e)))))
  (spin-until #(realized? result))
  (let [v (deref result 0 nil)]
    (check "evaluate-javascript! answers a JavaScriptCore value"
           (and (some? v) (not (instance? Exception v)) (js-value/is-string? v)) v)
    (check "and its value" (= "Tapi 42" (js-value/to-string v)) (some-> v js-value/to-string))))

(let [result (promise)]
  (web-view/evaluate-javascript! view "({a: 1, b: [true, 'x']})" -1 nil nil
                                 (fn [v r] (deliver result (web-view/evaluate-javascript-finish v r))))
  (spin-until #(realized? result))
  (let [v (deref result 0 nil)]
    (check "an object, as JSON" (= "{\"a\":1,\"b\":[true,\"x\"]}" (js-value/to-json v 0)) (some-> v (js-value/to-json 0)))
    (check "an object's property" (= 1 (js-value/to-int32 (js-value/object-get-property v "a"))))))

(let [result (promise)]
  (web-view/evaluate-javascript! view "no_such_thing()" -1 nil nil
                                 (fn [v r] (deliver result (try (web-view/evaluate-javascript-finish v r) nil
                                                                 (catch Exception e (ex-data e))))))
  (spin-until #(realized? result))
  (check "a script that throws is an exception from finish, keyed by its GError"
         (= :webkit-javascript-error/script-failed (:error (deref result 0 nil))) (deref result 0 nil)))

(reset! events [])
(web-view/load-uri! view "https://tapi.invalid/elsewhere")
(spin-until #(some (fn [[_ uri]] (= uri "https://tapi.invalid/elsewhere")) @decisions))
(spin-until #(seq @events))   ; a load that went ahead would report itself; a refused one waits it out
(check "a navigation the handler ignores does not happen"
       (= "https://tapi.invalid/page" (web-view/uri view)) (web-view/uri view))

(window/destroy! win)

(let [failed (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" (count @results) failed))
  (System/exit (if (zero? failed) 0 1)))
