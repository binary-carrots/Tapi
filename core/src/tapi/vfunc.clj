(ns tapi.vfunc
  "Virtual functions of a class defined in Clojure: what C code does with
  `widget_class->snapshot = my_snapshot` in class_init. Generated
  namespaces have two functions for each virtual function of their type:

      (class/defclass Gauge
        {:parent     (widget/gtype)
         :class-init (fn [klass]
                       (doto klass
                         (widget/override-measure!
                          (fn [self orientation for-size] [40 60 -1 -1]))
                         (widget/override-snapshot!
                          (fn [self snapshot]
                            (widget/parent-snapshot! Gauge self snapshot)))))})

  `override-x!` gives the class its function, called with the instance and
  C's arguments, converted as a signal handler's are. Out parameters are
  results: one is answered bare, several (or one after C's own result) as
  a vector. `parent-x` calls the version of the class's parent, as
  `GTK_WIDGET_CLASS (gauge_parent_class)->snapshot (...)` does. It takes
  the class whose function makes the call, not the instance's: the
  instance may be of a subclass, whose parent is the caller itself.

  If the function throws, or answers what C cannot take, the exception goes
  to `tapi.callback/on-error` and C gets zeros; it never crosses into C.

  C passes no user_data to a virtual function, so one C function pointer
  serves each virtual function, and the Clojure function is found from the
  instance's type. Functions are held for the life of the process, as GLib
  holds the class.

  An instance's functions run while it has its handle, and so its state.
  C may still call it after the handle was collected, as it frees the
  object: those calls go to the C function the class had. So clean up in
  `unrealize` (a widget that was shown, when its window closes), not in
  `unroot`, which a closed window may call only when it is freed."
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.callback :as callback]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]))

(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-parent "g_type_parent" [:size_t] :size_t)
(ffi/defcfn ^:private type-name-of "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private class-peek "g_type_class_peek" [:size_t] :pointer)
(ffi/defcfn ^:private type-fundamental "g_type_fundamental" [:size_t] :size_t)

(def ^:private type-interface 8)   ; G_TYPE_INTERFACE

;; virtual function name -> {GType {:handler f, :replaced pointer}}
(defonce ^:private overrides (atom {}))
(defonce ^:private callables (atom {}))   ; virtual function name -> pointer

(def ^:dynamic *from*
  "[name GType instance] while a parent-x function calls a class made here:
  the class to look from, for that one call."
  nil)

;; ---------------------------------------------------------------------------
;; Instances whose handle is gone
;;
;; C can call an object after its handle was collected: a window frees its
;; child when it is freed itself, and both handles went together. The
;; child's state is gone then, and a new handle would start from the
;; defaults, and in dispose bring the object back to life. So instances
;; are marked, on the C object, and a marked one without a handle gets the
;; C function its class had, as its signal handlers no longer run either.

(ffi/defcfn ^:private quark-from-string "g_quark_from_string" [:string] :uint)
(ffi/defcfn ^:private set-qdata "g_object_set_qdata" [:pointer :uint :pointer] :void)
(ffi/defcfn ^:private get-qdata "g_object_get_qdata" [:pointer :uint] :pointer)

(def ^:private had-handle (delay (quark-from-string "tapi-had-handle")))

(defn mark!
  "Records on the C object `p` that it has had a handle."
  [p]
  (set-qdata p @had-handle 1))

(defn- forgotten?
  "Whether `p` had a handle and has none now. Marks it when it never had."
  [p]
  (and (nil? (own/live p))
       (or (not (ffi/null? (get-qdata p @had-handle)))
           (do (mark! p) false))))

;; ---------------------------------------------------------------------------
;; From C

(defn- entry-from
  "The override of `vf` that type `g` has or inherits, or nil."
  [vf g]
  (let [m (get @overrides vf)]
    (loop [g g]
      (when-not (zero? g)
        (or (get m g) (recur (type-parent g)))))))

(defn lookup
  "The handler for a call of `vf` on instance `p`, or nil when the call
  belongs to the C function the class had. Public because the pointers
  `descr` builds call it."
  [vf p]
  (when-not (forgotten? p)
    (if-let [[v g q] *from*]
      (if (and (= v vf) (= q p))
        (when-let [e (entry-from vf g)]
          ;; what the function calls in turn starts from the instance again
          (fn [& args] (binding [*from* nil] (apply (:handler e) args))))
        (:handler (entry-from vf (obj/instance-gtype p))))
      (:handler (entry-from vf (obj/instance-gtype p))))))

(defn replaced
  "The C function `vf` had before any class made here, for instance `p`;
  0 when there was none. Public for `descr`."
  [vf p]
  (loop [g (obj/instance-gtype p), found 0]
    (if (zero? g)
      found
      (recur (type-parent g) (or (:replaced (get-in @overrides [vf g])) found)))))

(defn cached-callable
  "The pointer for virtual function `vf`, made by `make` the first time.
  Public because `descr` expands to it."
  [vf make]
  (or (get @callables vf)
      (let [c (make)]
        (get (swap! callables #(if (% vf) % (assoc % vf c))) vf))))

(defmacro descr
  "A virtual function's descriptor: the literal map `m`,

      {:name \"Gtk.Widget.contains\" :offset 328
       :args [{:ffi :double :marshal :none} {:ffi :double :marshal :none}]
       :ret  {:ffi :int :marshal :boolean}}

  with its C function pointer added under :callable. :args are C's
  arguments after the instance; an out parameter is {:ffi :pointer
  :marshal :out :inner {...}}. Every :ffi must be a literal keyword: the
  pointer is built at compile time."
  [m]
  (let [vf     (:name m)
        types  (into [:pointer] (map :ffi) (:args m))
        ret    (:ffi (:ret m))
        params (mapv #(symbol (str "p" %)) (range (count types)))]
    (when-not (every? keyword? (conj types ret))
      (throw (ex-info (str "tapi.vfunc/descr needs literal :ffi keywords, got " (pr-str types ret))
                      {:type :tapi/bad-vfunc-descriptor :descriptor m})))
    `(assoc ~m :callable
            (cached-callable
             ~vf
             (fn []
               (let [call# (ffi/pointer-fn ~types ~ret)]
                 (ffi/foreign-callable
                  (fn ~params
                    (if-let [f# (lookup ~vf ~(first params))]
                      (f# ~@params)
                      (let [c# (replaced ~vf ~(first params))]
                        (if (zero? c#) ~(signal/zero-for ret) (call# c# ~@params)))))
                  ~types ~ret :collect-safe)))))))

;; ---------------------------------------------------------------------------
;; Conversions, chosen once per override

(defn- bad-result! [vf expected r]
  (throw (ex-info (str "the function for " vf " must return " expected ", got " (pr-str r))
                  {:type :tapi/bad-return :vfunc vf :expected expected :value r})))

(defn- handler
  "The function the pointer calls, with all of C's arguments: converts
  them, calls `f`, writes the out parameters and answers C's result."
  [{vf :name :keys [args ret]} f]
  (let [outs   (filterv #(= :out (:marshal (second %))) (map-indexed vector args))
        ins    (filterv #(not= :out (:marshal (second %))) (map-indexed vector args))
        convs  (mapv (fn [[i a]] [i (signal/arg-converter a)]) ins)
        out    (signal/result-converter vf ret)
        zero   (signal/zero-for (:ffi ret))
        void?  (= :void (:ffi ret))
        wconvs (mapv (fn [[i {:keys [inner]}]] [i (:ffi inner) (signal/result-converter vf inner)]) outs)
        fail   (fn [e]
                 (try (@callback/on-error vf e) (catch Exception _ nil))
                 zero)]
    (if (empty? outs)
      (case (count convs)
        0 (fn [p] (try (out (f (own/acquire p))) (catch Exception e (fail e))))
        1 (let [[[_ c0]] convs]
            (fn [p a] (try (out (f (own/acquire p) (c0 a))) (catch Exception e (fail e)))))
        (fn [p & more]
          (try (out (apply f (own/acquire p) (map (fn [[_ c] a] (c a)) convs more)))
               (catch Exception e (fail e)))))
      (let [n     (+ (count outs) (if void? 0 1))
            write (fn [cargs i t v]
                    ;; C may pass NULL for one it does not want
                    (let [q (nth cargs i)]
                      (when-not (ffi/null? q) (ffi/write q t v))))]
        (fn [p & more]
          (let [cargs (vec more)]
            (try
              (let [r  (apply f (own/acquire p) (map (fn [[i c]] (c (nth cargs i))) convs))
                    rs (if (= 1 n) [r] r)
                    _  (when-not (and (sequential? rs) (= n (count rs)))
                         (bad-result! vf (str "a vector of " n " values") r))
                    ;; all converted before any is written
                    vs (mapv (fn [[i t c] v] [i t (c v)]) wconvs (if void? rs (rest rs)))
                    rv (if void? nil (out (first rs)))]
                (doseq [[i t v] vs] (write cargs i t v))
                rv)
              (catch Exception e
                (doseq [[i t _] wconvs] (write cargs i t (signal/zero-for t)))
                (fail e)))))))))

;; ---------------------------------------------------------------------------
;; From generated code

(defn- bad! [msg data]
  (throw (ex-info msg (merge {:type :tapi/bad-class} data))))

(defn- implementing-type
  "The type whose functions `klass` holds: a class structure's own type, or
  for an interface structure of `owner` the type implementing it; nil
  when `klass` is neither."
  [klass owner]
  (when (and (integer? klass) (>= klass 65536))
    (let [g (ffi/read klass :size_t abi/class-type)]
      (if (= type-interface (type-fundamental owner))
        (when (= g owner) (ffi/read klass :size_t abi/interface-instance-type))
        (when-not (zero? (type-is-a g owner)) g)))))

(defn override!
  "Sets the virtual function of descriptor `d` in `klass` to `f` and
  answers `klass`. `owner` is the GType that declares it: a class, and
  `klass` is a class structure (from :class-init), or an interface, and
  `klass` is its structure (from :implements in tapi.class)."
  [klass owner {vf :name :keys [offset callable] :as d} f]
  (let [g (implementing-type klass owner)]
    (when-not g
      (bad! (str "override of " vf ": expected "
                 (if (= type-interface (type-fundamental owner))
                   (str "the " (type-name-of owner) " structure :implements gives its function")
                   (str "the class structure :class-init is given, of a class derived from "
                        (type-name-of owner)))
                 ", got " (pr-str klass))
            {:vfunc vf :value klass}))
    (when-not (ifn? f)
      (bad! (str "override of " vf ": expected a function, got " (pr-str f)) {:vfunc vf :value f}))
    (let [had (ffi/read klass :pointer offset)]
      (swap! overrides assoc-in [vf g]
             (cond-> {:handler (handler d f)}
               (not= had callable) (assoc :replaced had))))
    (ffi/write klass :pointer callable offset)
    klass))

(defn parent-of
  "[GType, C function pointer] of the parent of class `cls` (made with
  defclass) for virtual function `vf`. Public for `parent-fn`."
  [cls vf offset]
  (let [g (if (map? cls) (:gtype cls) cls)]
    (when-not (and (integer? g) (pos? g))
      (bad! (str "parent version of " vf ": expected the class whose function calls it, got " (pr-str cls))
            {:vfunc vf :value cls}))
    (let [pg (type-parent g)
          k  (if (zero? pg) 0 (class-peek pg))
          fp (if (or (zero? k)) 0 (ffi/read k :pointer offset))]
      (when (zero? fp)
        (bad! (str (type-name-of g) "'s parent has no " vf) {:vfunc vf :value cls}))
      [pg fp])))

(defn ours?
  "Whether `fp` is the pointer made here for `vf`. Public for `parent-fn`."
  [vf fp]
  (= fp (get @callables vf)))

(defmacro parent-fn
  "A function (class instance & C arguments) that calls the parent class's
  version of virtual function `vf`, found at `offset` in its class
  structure, of C signature `types` -> `ret` (literals)."
  [vf offset types ret]
  (let [params (mapv #(symbol (str "p" %)) (range (count types)))]
    `(let [call# (ffi/pointer-fn ~types ~ret)]
       (fn [cls# ~@params]
         (let [[g# fp#] (parent-of cls# ~vf ~offset)]
           (if (ours? ~vf fp#)
             (binding [*from* [~vf g# ~(first params)]] (call# fp# ~@params))
             (call# fp# ~@params)))))))
