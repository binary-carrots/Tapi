(ns it.gtk-templates
  "Widget classes with a template, a UI file in a GResource. Needs a display
  and glib-compile-resources:

      xvfb-run -a jolt -A:dev run -m it.gtk-templates"
  (:require [clojure.java.shell :as sh]
            [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.callback :as callback]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.property :as prop]
            [tapi.resource :as resource]
            [tapi.signal :as signal]
            [tapi.template :as template]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.editable :as editable]
            [gtk.entry :as entry]
            [gtk.label :as label]
            [gtk.switch :as switch]
            [gtk.text-buffer :as buffer]
            [gtk.widget :as widget]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn emit "g_signal_emit_by_name" [:pointer :string] :void)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(def reported (atom []))
(reset! callback/on-error (fn [what e] (swap! reported conj [what (ex-message e)])))

(defn click! [b] (emit (obj/ptr b) "clicked"))
(defn message [f] (try (f) nil (catch Exception e (ex-message e))))
(defn track [p] (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))

;; --- UI files, compiled here ------------------------------------------------

(def dir (str (System/getProperty "java.io.tmpdir") "/tapi-templates-" (System/nanoTime)))

(defn ui [cls parent body]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<interface><template class=\"" cls
       "\" parent=\"" parent "\">" body "</template></interface>"))

(defn child-xml [cls attrs body] (str "<child><object class=\"" cls "\" " attrs ">" body "</object></child>"))

(def files
  {"greet.ui"
   (ui "TplGreet" "GtkBox"
       (str "<!-- <object class=\"NoSuchThing\" id=\"ghost\"/> -->"
            "<property name=\"spacing\">7</property>"
            "<property name=\"mood\">sunny</property>"
            (child-xml "GtkEntry" "id='name-entry'" "")
            (child-xml "GtkLabel" "id=\"greeting\"" "<property name=\"label\">Zażółć</property>")
            (child-xml "GtkButton" "id=\"ok\"" "<signal name=\"clicked\" handler=\"on-greet\"/>")
            (child-xml "GtkSwitch" "id=\"toggle\""
                       (str "<signal name=\"state-set\" handler=\"on-state\" swapped=\"yes\"/>"
                            "<signal name=\"notify::active\" handler=\"on-notify\"/>"))
            (child-xml "GtkTextView" ""
                       (str "<property name=\"buffer\"><object class=\"GtkTextBuffer\" id=\"buffer\">"
                            "<signal name=\"insert-text\" handler=\"on-insert\"/></object></property>"))
            (child-xml "TplRow" "id=\"row\"" (str "<property name=\"title\">from outside</property>"
                                                "<signal name=\"picked\" handler=\"on-picked\"/>"))
            (child-xml "GtkLabel" "id=\"bound\""
                       (str "<binding name=\"label\"><closure type=\"gchararray\" function=\"shout\">"
                            "<lookup name=\"mood\">TplGreet</lookup></closure></binding>"))))
   "row.ui"      (ui "TplRow" "GtkBox" (child-xml "GtkLabel" "id=\"label\"" ""))
   "wrong.ui"    (ui "TplOther" "GtkBox" "")
   "handler.ui"  (ui "TplHandler" "GtkBox" (child-xml "GtkButton" "" "<signal name=\"clicked\" handler=\"on-gret\"/>"))
   "type.ui"     (ui "TplType" "GtkBox" (child-xml "GtkButtonn" "" ""))
   "id.ui"       (ui "TplId" "GtkBox" (child-xml "GtkLabel" "id=\"lable\"" ""))
   "kind.ui"     (ui "TplKind" "GtkBox" (child-xml "GtkLabel" "id=\"entry\"" ""))
   "property.ui" (ui "TplProperty" "GtkBox" (child-xml "GtkLabel" "id=\"l\"" "<property name=\"no-such\">1</property>"))
   "outer.ui"    (ui "TplOuter" "GtkBox" (child-xml "TplProperty" "" ""))})

(defn compile! []
  (.mkdirs (java.io.File. dir))
  (doseq [[n s] files] (spit (str dir "/" n) s))
  (spit (str dir "/t.gresource.xml")
        (str "<gresources><gresource prefix=\"/org/tapi/test\">"
             (str/join (map #(str "<file>" % "</file>") (keys files))) "</gresource></gresources>"))
  (let [{:keys [exit err]} (sh/sh "glib-compile-resources" (str "--sourcedir=" dir) (str dir "/t.gresource.xml"))]
    (when-not (zero? exit) (throw (ex-info (str "glib-compile-resources: " err) {}))))
  (with-open [in (java.io.FileInputStream. (str dir "/t.gresource"))] (.readAllBytes in)))

;; --- Classes ------------------------------------------------------------------

(def calls (atom []))
(defn path [n] (str "/org/tapi/test/" n))

(class/defclass Row
  {:parent (box/gtype) :type-name "TplRow" :template "/org/tapi/test/row.ui"
   :properties {:title :string}
   :signals {:picked {:args [:string] :ret :boolean}}
   :children {:label (label/gtype)}})

(defn on-greet [button self]
  (swap! calls conj [:greet (obj/type-name button) (obj/type-name self)])
  (label/set-label! (:greeting self) (str "Hello " (editable/text (:name-entry self)))))

(def greet-options
  {:parent     (box/gtype) :template "/org/tapi/test/greet.ui"
   :properties {:mood :string}
   :children   {:name-entry (entry/gtype) :greeting (label/gtype) :ok (button/gtype)
                :toggle (switch/gtype) :buffer (buffer/gtype) :row Row :bound (widget/gtype)}
   :callbacks  {:on-greet  on-greet
                :on-state  (fn [self on? toggle] (swap! calls conj [:state (obj/type-name self) on? (obj/type-name toggle)]) true)
                :on-notify (fn [_ property self] (swap! calls conj [:notify property (obj/type-name self)]))
                :on-insert (fn [_ _iter text n self] (swap! calls conj [:insert text n (obj/type-name self)]))
                :on-picked (fn [row text self] (swap! calls conj [:picked (obj/type-name row) text (obj/type-name self)]) true)
                :shout     (fn [_this mood _self] (str (some-> mood str/upper-case) "!"))}})
(def Greet (class/register! "TplGreet" greet-options))
(class/defclass SubGreet {:parent Greet :type-name "TplSubGreet" :properties {:extra {:type :int :default 3}}})

(defn run []
  (check "before the resource is registered, new says so"
         (str/includes? (str (message #(class/new (class/register! "TplNone" {:parent (box/gtype) :template (path "none.ui")}))))
                        "no such file in the registered resources"))
  (resource/register-bytes! "t" (compile!))

  (let [g (class/new Greet)]
    (check "the file's properties are set, the class's own too"
           (= [7 "sunny"] [(box/spacing g) (:mood @(class/state g))]) @(class/state g))
    (check "children by name" (= "Zażółć" (label/label (:greeting g))))
    (check "by destructuring" (let [{:keys [greeting name-entry]} g] (and (= greeting (:greeting g)) (some? name-entry))))
    (check "the same handle each time" (identical? (:row g) (:row g)))
    (check "an object that is no widget" (= "GtkTextBuffer" (obj/type-name (:buffer g))))
    (check "a widget with a template inside another, with its state"
           (and (= "GtkLabel" (obj/type-name (:label (:row g)))) (= "from outside" (:title @(class/state (:row g))))))
    (editable/set-text! (:name-entry g) "Ada")
    (click! (:ok g))
    (check "a handler gets the emitter, then the instance" (= [[:greet "GtkButton" "TplGreet"]] @calls) @calls)
    (check "and does its work" (= "Hello Ada" (label/label (:greeting g))))
    (reset! calls [])
    (switch/set-active! (:toggle g) true)
    (check "swapped: the instance first; notify gives the property's name"
           (= #{[:state "TplGreet" true "GtkSwitch"] [:notify :active "TplGreet"]} (set @calls)) @calls)
    (reset! calls [])
    (buffer/set-text! (:buffer g) "hey" -1)
    (check "a boxed and a string argument" (= [[:insert "hey" 3 "TplGreet"]] @calls) @calls)
    (reset! calls [])
    (check "a signal of a class made here, its handler's answer returned"
           (and (true? (signal/emit! (:row g) :picked "two"))
                (= [[:picked "TplRow" "two" "TplGreet"]] @calls))
           @calls)
    (swap! (class/state g) assoc :mood "fine")
    (check "a closure in a binding" (= "FINE!" (label/label (:bound g))) (label/label (:bound g)))
    (check "a name that is no child throws, naming them"
           (str/includes? (str (message #(:greting g))) "TplGreet has no child :greting; its :children are :bound, :buffer"))
    (check "get with a default does not" (= :none (get g :greting :none)))
    (check "nor has a plain widget children" (str/includes? (str (message #(:x (:ok g)))) "GtkButton has no child :x"))
    ;; reload: the same class, new functions
    (class/register! "TplGreet" (assoc-in greet-options [:callbacks :on-greet] (fn [_ self] (label/set-label! (:greeting self) "reloaded"))))
    (click! (:ok g))
    (check "redefining the class replaces its callbacks, for live widgets too" (= "reloaded" (label/label (:greeting g))))
    (class/register! "TplGreet" greet-options)
    (reset! reported [])
    (class/register! "TplGreet" (assoc-in greet-options [:callbacks :on-greet] (fn [_ _] (throw (ex-info "boom" {})))))
    (click! (:ok g))
    (check "a handler that throws is reported" (= [["TplGreet :on-greet" "boom"]] @reported) @reported)
    (class/register! "TplGreet" greet-options))

  (let [s (class/new SubGreet {:extra 5})]
    (reset! calls [])
    (check "a subclass has the template and its children" (= "Zażółć" (label/label (:greeting s))))
    (check "and the state of both classes" (= {:mood "sunny" :extra 5} @(class/state s)) @(class/state s))
    (check "its handle is of the subclass" (= "TplSubGreet" (obj/type-name s)))
    (click! (:ok s))
    (check "as is what a handler gets" (= [[:greet "GtkButton" "TplSubGreet"]] @calls) @calls))

  ;; --- Mistakes ---------------------------------------------------------------
  (reset! reported [])
  (doseq [[what tn file opts expected]
          [["another class's template" "TplWrong" "wrong.ui" {} "for class \"TplOther\""]
           ["a handler not in :callbacks" "TplHandler" "handler.ui" {:callbacks {:on-greet on-greet}} "\"on-gret\", which is not in :callbacks (they are: :on-greet)"]
           ["a type GTK does not know" "TplType" "type.ui" {} "class \"GtkButtonn\", which is not known"]
           ["a child not in the file" "TplId" "id.ui" {:children {:label (label/gtype)}} "no object with id \"label\", named in :children (ids: lable)"]
           ["a child of another type" "TplKind" "kind.ui" {:children {:entry (entry/gtype)}} "child :entry is a GtkLabel in the file, not a GtkEntry"]
           ["what only GTK can tell" "TplProperty" "property.ui" {:children {:l (label/gtype)}} "GTK could not build the template"]]]
    (let [c (class/register! tn (merge {:parent (box/gtype) :template (path file)} opts))
          m (message #(class/new c))]
      (check (str "new throws for " what) (str/includes? (str m) expected) m)
      (check "  the second time too" (= m (message #(class/new c))))))
  (check "and for a broken one inside"
         (str/includes? (str (message #(class/new (class/register! "TplOuter" {:parent (box/gtype) :template (path "outer.ui")}))))
                        "TplProperty"))
  (doseq [[what opts expected]
          [["a template of a class that is no widget" {:template (path "x.ui")} ":template needs a widget class"]
           ["a path that is none" {:parent (box/gtype) :template "x.ui"} "must be the path of a UI file"]
           ["children without a template" {:parent (box/gtype) :children {:a (label/gtype)}} ":children needs a :template"]
           ["a child's name as a string" {:parent (box/gtype) :template (path "x.ui") :children {"a" (label/gtype)}} ":children must be a map of keyword"]
           ["a callback that is no function" {:parent (box/gtype) :template (path "x.ui") :callbacks {:a "f"}} ":callbacks must be a map of keyword"]]]
    (let [m (message #(class/register! "TplBad" opts))]
      (check (str "defclass refuses " what) (str/includes? (str m) expected) m)))

  ;; --- Lifetime ---------------------------------------------------------------
  (dotimes [_ 4] (own/collect!))
  (let [closures (template/closure-count)
        weak     (mapv (fn [_]
                         (let [g (class/new Greet)]
                           (swap! (class/state g) assoc :self g :child (:greeting g))   ; a cycle
                           (click! (:ok g))
                           (track (obj/ptr g))))
                       (range 100))]
    (check "each instance has its closures" (<= (+ closures 400) (template/closure-count)) (template/closure-count))
    (dotimes [_ 4] (own/collect!))
    (check "instances that refer to themselves are freed" (<= (count (filter alive? weak)) 1) (count (filter alive? weak)))
    (check "and their closures" (<= (template/closure-count) (+ closures 5)) [closures (template/closure-count)])))

(gtk-init)
(own/claim-main-thread!)
(try (run)
     (catch Throwable e (check "the suite ran to its end" false (ex-message e)))
     (finally (doseq [f (reverse (file-seq (java.io.File. dir)))] (.delete f))))
(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
