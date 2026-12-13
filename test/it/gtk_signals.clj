(ns it.gtk-signals
  "Signals of a class's own (tapi.signal/new!, :signals in defclass), and
  connect!/emit! by name, with real GTK. Needs a display:

      xvfb-run -a jolt -A:dev run -m it.gtk-signals"
  (:require [jolt.ffi :as ffi]
            [tapi.callback :as callback]
            [tapi.class :as class]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]
            [gtk.box :as box]
            [gtk.button :as button]
            [gtk.label :as label]))

(ffi/defcfn gtk-init "gtk_init" [] :void)
(ffi/defcfn g-weak "g_object_add_weak_pointer" [:pointer :pointer] :void)
(ffi/defcfn orientation-gtype "gtk_orientation_get_type" [] :size_t)

(def results (atom []))
(defn check [label ok? & [detail]]
  (swap! results conj (boolean ok?))
  (println (if ok? "PASS" "FAIL") label (if (and (not ok?) detail) (pr-str detail) "")))

(defn track [p]
  (let [s (ffi/alloc :pointer)] (ffi/write s :pointer p) (g-weak p s) s))
(defn alive? [s] (not (ffi/null? (ffi/read s :pointer))))
(defn settle! [] (loop [i 0] (when (and (< i 20) (pos? (own/collect!))) (recur (inc i)))))

(defn thrown [f]
  (try (f) nil (catch Exception e {:message (ex-message e) :data (ex-data e)})))

(def errors (atom []))
(reset! signal/on-error (fn [what e] (swap! errors conj [what (ex-message e)])))
(def class-errors (atom []))
(reset! callback/on-error (fn [what e] (swap! class-errors conj [what (ex-message e)])))

(gtk-init)
(own/claim-main-thread!)

;; ---------------------------------------------------------------------------
;; Classes

;; the shortcut
(class/defclass Doc
  {:type-name "SigDoc"
   :signals   {:saved   {:args [:string]}
               :changed {}}})

;; what C does: g_signal_new in class_init
(class/defclass Row
  {:type-name  "SigRow"
   :parent     (box/gtype)
   :class-init (fn [klass]
                 (signal/new! klass :picked {:args [(label/gtype) :int :double :boolean]})
                 (signal/new! klass :close-attempt {:args [:int] :ret :boolean})
                 (signal/new! klass :score {:ret :int})
                 (signal/new! klass :turned {:args [(orientation-gtype)]})
                 (signal/new! klass :docked {:args [Doc]}))})

(class/defclass SubRow
  {:type-name "SigSubRow"
   :parent    Row
   :signals   {:extra {:args [:uint :int64]}}})

;; ---------------------------------------------------------------------------
;; Connecting and emitting

(let [d    (class/new Doc)
      seen (atom [])]
  (signal/connect! d :saved (fn [self path] (swap! seen conj [(identical? self d) path])))
  (signal/connect! d "changed" (fn [self] (swap! seen conj :changed)))
  (check "emit! answers nil for a signal with no result"
         (nil? (signal/emit! d :saved "/tmp/todo.txt")))
  (signal/emit! d :changed)
  (signal/emit! d "saved" nil)
  (check ":signals: handlers get the instance's own handle, then the arguments"
         (= [[true "/tmp/todo.txt"] :changed [true nil]] @seen) @seen))

(let [r    (class/new Row)
      l    (label/new "x")
      seen (atom nil)]
  (signal/connect! r :picked (fn [self lab n x b] (reset! seen [(identical? self r) (identical? lab l) n x b])))
  (signal/emit! r :picked l 7 2.5 true)
  (check "new! in :class-init: an object, numbers and a boolean arrive converted"
         (= [true true 7 2.5 true] @seen) @seen)

  (check "a boolean signal with no handlers answers false"
         (false? (signal/emit! r :close-attempt 1)))
  (let [calls (atom [])]
    (signal/connect! r :close-attempt (fn [_ n] (swap! calls conj [:first n]) true))
    (signal/connect! r :close-attempt (fn [_ n] (swap! calls conj [:second n]) false))
    (check "a boolean signal stops at the first handler answering true"
           (and (true? (signal/emit! r :close-attempt 3)) (= [[:first 3]] @calls))
           @calls))

  (signal/connect! r :score (fn [_] 1))
  (signal/connect! r :score (fn [_] 42))
  (check "otherwise the last handler's answer is the result" (= 42 (signal/emit! r :score)))

  (let [o (atom nil)]
    (signal/connect! r :turned (fn [_ x] (reset! o x)))
    (signal/emit! r :turned :vertical)
    (check "an enum GType: keywords both ways" (= :vertical @o) @o))

  (let [got (atom nil) d (class/new Doc)]
    (signal/connect! r :docked (fn [_ x] (reset! got x)))
    (signal/emit! r :docked d)
    (check "a defclass class as a type" (identical? d @got))
    (check "an object of another type is refused"
           (= :tapi/bad-signal-arguments (:type (:data (thrown #(signal/emit! r :docked (label/new "no"))))))))

  (let [m (:message (thrown #(signal/emit! r :picked l 7)))]
    (check "emit! counts the arguments, naming the types"
           (= "SigRow::picked takes 4 arguments (GtkLabel, gint, gdouble, gboolean), got 2" m) m))
  (let [e (thrown #(signal/emit! r :picked l "seven" 2.5 true))]
    (check "emit! checks each argument before C sees it"
           (and (= :tapi/bad-signal-arguments (:type (:data e)))
                (= "Cannot emit SigRow::picked: argument 2 must be an integer (gint), got \"seven\""
                   (:message e)))
           e))
  (let [e (thrown #(signal/emit! r :pickd))]
    (check "an unknown signal says so" (= :tapi/unknown-signal (:type (:data e))) e))
  (let [e (thrown #(signal/connect! r :pickd (fn [_])))]
    (check "connecting to one too" (= :tapi/unknown-signal (:type (:data e))) e))

  (let [s (class/new SubRow) got (atom [])]
    (signal/connect! s :picked (fn [_ _ n _ _] (swap! got conj n)))
    (signal/connect! s :extra (fn [_ a b] (swap! got conj [a b])))
    (signal/emit! s :picked nil 5 0.0 false)
    (signal/emit! s :extra 4294967295 -9007199254740993)
    (check "a subclass inherits its parent's signals beside its own"
           (= [5 [4294967295 -9007199254740993]] @got) @got)))

;; ---------------------------------------------------------------------------
;; Handlers that go wrong

(let [r (class/new Row)]
  (reset! errors [])
  (signal/connect! r :score (fn [_] (throw (ex-info "boom" {}))))
  (check "a handler that throws: on-error gets it, the emitter 0"
         (and (= 0 (signal/emit! r :score))
              (= [["SigRow::score" "boom"]] @errors))
         @errors))
(let [r (class/new Row)]
  (reset! errors [])
  (signal/connect! r :score (fn [_] "lots"))
  (check "a result that does not suit is reported, not passed on"
         (and (= 0 (signal/emit! r :score))
              (= 1 (count @errors))
              (= "the SigRow::score handler must return an integer (gint), got \"lots\"" (second (first @errors))))
         @errors))
(reset! errors [])

;; ---------------------------------------------------------------------------
;; Any signal by name, not only our own

(let [b (button/new-with-label "a") n (atom 0) labels (atom [])]
  (signal/connect! b :clicked (fn [_] (swap! n inc)))
  (signal/emit! b :clicked)
  (check "a library's signal, connected and emitted by name" (= 1 @n) @n)
  (signal/connect! b "notify::label" (fn [_ pname] (swap! labels conj pname)))
  (button/set-label! b "b")                              ; GTK emits it
  (check "a detailed name, emitted by GTK" (= [:label] @labels) @labels))

;; ---------------------------------------------------------------------------
;; Errors in new!, which runs in class_init

(class/defclass Dup
  {:type-name "SigDup" :parent (button/gtype) :signals {:clicked {}}})
(class/defclass BadType
  {:type-name "SigBadType" :signals {:x {:args [:text]}}})
(class/defclass BadName
  {:type-name "SigBadName" :signals {:saved? {}}})

(doseq [[c expected] [[Dup "SigDup::clicked is a signal of SigDup or its ancestors already"]
                      [BadType "SigBadType::x: :text is not a type a signal can take"]
                      [BadName "SigBadName: signal :saved? is not a GObject signal name"]]]
  (let [m (:message (thrown #(class/new c)))]
    (check (str "new throws: " expected) (some-> m (.contains expected)) m)))
(check "a :signals that is not a map of maps is refused at once"
       (= :tapi/bad-class (:type (:data (thrown #(class/register! "SigBadShape" {:signals {:a [:int]}}))))))
(check "new! outside class_init says what it needs"
       (some-> (:message (thrown #(signal/new! 5 :x {}))) (.startsWith "new! needs a class structure")))

;; ---------------------------------------------------------------------------
;; Lifetimes

(settle!)
(let [before (signal/handler-count)
      slot   (atom nil)]
  (let [r (class/new Row)]
    (signal/connect! r :score (fn [_] (count (str r))))      ; captures its own instance
    (reset! slot (track (obj/ptr r))))
  (settle!)
  (check "a handler capturing its instance is freed with it"
         (and (not (alive? @slot)) (= before (signal/handler-count)))
         [(alive? @slot) before (signal/handler-count)]))

(let [d      (class/new Doc)
      before (signal/handler-count)
      n      (atom 0)
      id     (signal/connect! d :changed (fn [_] (swap! n inc)))]
  (signal/emit! d :changed)
  (signal/disconnect! d id)
  (signal/emit! d :changed)
  (check "disconnect! by the id connect! answered" (= 1 @n) @n)
  (check "and the handler is gone" (= before (signal/handler-count))))

(check "nothing was reported to on-error" (empty? @errors) @errors)

(let [n (count @results) bad (count (remove true? @results))]
  (println (format "\n%d checks, %d failed" n bad))
  (System/exit (if (zero? bad) 0 1)))
