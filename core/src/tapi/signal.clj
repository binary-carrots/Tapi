(ns tapi.signal
  "Signals: connecting plain Clojure functions, and signals of your own.

  The generated `connect-x!` functions connect through `connect!` with a
  descriptor. Any signal can also be connected, and emitted, by name:

      (signal/connect! row :saved (fn [row path] ...))   ; g_signal_connect
      (signal/emit! row :saved \"/tmp/todo.txt\")          ; g_signal_emit_by_name

  A class made with tapi.class/defclass gets signals of its own in
  `:class-init`, as C makes them in class_init (or with `:signals`):

      (signal/new! klass :saved {:args [:string]})       ; g_signal_new

  A handler belongs to the handle it was connected through, not to a global
  table: the handle holds the handler, and the C side reaches it only through
  a weak reference. That is what lets a handle and a closure that captures it
  be collected together (see tapi.ownership). While C owns the object the handle
  is held strongly, so its handlers keep working.

  GLib's user_data is the handler's id: one foreign-callable per C signature
  serves every connection, finding its handler by that id. GLib's destroy
  notification (the object is finalized, or the handler is disconnected)
  removes the registry entry.

  Needs libgobject-2.0 declared under :jolt/native in deps.edn."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.value :as value]
            [tapi.variant :as variant]))

(ffi/defcfn ^:private g-signal-connect-data
  "g_signal_connect_data"
  [:pointer :string :pointer :pointer :pointer :int]
  :ulong)

(ffi/defcfn ^:private param-spec-get-name
  "g_param_spec_get_name"
  [:pointer]
  :string)

(ffi/defcfn ^:private g-strdup "g_strdup" [:string] :pointer)

(ffi/defcfn ^:private g-signal-handler-disconnect
  "g_signal_handler_disconnect"
  [:pointer :ulong]
  :void)

;; id -> {:ref WeakReference<handler> :owner WeakReference<handle>}
;; handler is {:id id :fn f}, f taking the instance and the signal's arguments
(defonce ^:private registry (atom {}))
(defonce ^:private next-id (atom 0))

(defn handler-count
  "Number of handlers currently registered, for diagnostics and tests."
  []
  (count @registry))

(defonce on-error
  (atom (fn [signal e]
          (binding [*out* *err*]
            (println (str "tapi.signal: handler for \"" signal "\" threw: " (ex-message e)))))))

(defonce ^:private destroy-notify
  ;; GClosureNotify: void (*)(gpointer data, GClosure *closure)
  (ffi/foreign-callable
   (fn [id _closure]
     (when-let [{:keys [owner]} (get @registry id)]
       (swap! registry dissoc id)
       (when-let [h (some-> owner (.get))]
         (swap! (obj/handlers h) (fn [v] (filterv #(not= id (:id %)) v)))))
     nil)
   [:pointer :pointer] :void :collect-safe))

(defn lookup
  "The function of live handler `id`, or nil. Public because the callables
  built by `callable-for` call it."
  [id]
  (when-let [e (get @registry id)]
    (:fn (.get (:ref e)))))

;; ---------------------------------------------------------------------------
;; Callables, one per C signature
;;
;; GLib passes the handler id as user_data, the callback's last argument, so
;; one callable serves every connection with the same C signature: it finds
;; its handler by that id. foreign-callable is a macro that wants literal type
;; vectors, so `sig` builds the callable at compile time from a literal
;; descriptor. Nothing is compiled at run time, which keeps `eval` (and the
;; compiler) out of built binaries. Each signature's callable is made once
;; and kept for the life of the process (there are few distinct signatures).

(defonce ^:private callables (atom {}))   ; [c-args ret-ffi] -> callable

(defn zero-for
  "What C gets when no handler answers: nothing for void, 0 otherwise.
  Public because `sig` expands to it."
  [ret-ffi]
  (case ret-ffi :void nil (:float :double) 0.0 0))

(defn cached-callable
  "The callable for signature key `k`, made by `make` the first time.
  Public because `sig` expands to it."
  [k make]
  (or (get @callables k)
      (let [c (make)]
        (get (swap! callables #(if (% k) % (assoc % k c))) k))))

(defmacro sig
  "A signal descriptor for `connect!`: the literal map `m`,

      {:args [{:ffi :int :marshal :boolean}] :ret {:ffi :void :marshal :none}}

  with the callable for its C signature added under :callable. Every :ffi
  must be a literal keyword, since the callable is built at compile time.
  Cheap to evaluate repeatedly: the callable is made once per signature."
  [m]
  (let [ffi-of  (fn [d]
                  (let [t (:ffi d)]
                    (when-not (keyword? t)
                      (throw (ex-info (str "tapi.signal/sig needs literal :ffi keywords, got " (pr-str t))
                                      {:type :tapi/bad-signal-descriptor :descriptor m})))
                    t))
        c-args  (-> [:pointer] (into (map ffi-of (:args m))) (conj :pointer))
        ret-ffi (ffi-of (:ret m))
        params  (mapv #(symbol (str "p" %)) (range (count c-args)))
        zero    (zero-for ret-ffi)]
    `(assoc ~m :callable
            (cached-callable
             ~[c-args ret-ffi]
             (fn []
               (ffi/foreign-callable
                (fn ~params
                  (let [handler# (lookup ~(peek params))]
                    (if handler# (handler# ~@(pop params)) ~zero)))
                ~c-args ~ret-ffi :collect-safe))))))

;; ---------------------------------------------------------------------------
;; Conversions, chosen once per connection

(defn arg-converter
  "The converter for one argument C passes to a handler (a signal's or a
  tapi.callback's), from its C representation."
  [{:keys [marshal table gtype]}]
  (case marshal
    :boolean     tapi/gboolean->bool
    :enum        #(tapi/enum-> table %)
    :flags       #(tapi/flags-> table %)
    :object      own/acquire
    :fundamental tapi/ptr->obj
    ;; notify's ParamSpec: the handler gets the property's name
    :param-name  #(keyword (param-spec-get-name %))
    ;; borrowed for the emission: a boxed value is copied into a handle
    :record      (if gtype #(boxed/copy gtype %) tapi/ptr->obj)
    ;; a handle with a reference of its own (`@v` for the Clojure value)
    :variant     variant/borrow
    identity))

(defn- bad-return!
  "Throws for a handler result C cannot take. Thrown inside the handler's
  try, so it is reported like any other handler error and C gets 0."
  [signal expected r]
  (throw (ex-info (str "the " signal " handler must return " expected ", got " (pr-str r))
                  {:type :tapi/bad-return :signal signal :expected expected :value r})))

(defn result-converter
  "The converter for a handler's result, as return descriptor `ret` says;
  `signal` names the signal or callback type in error messages. An object
  or string C takes ownership of (`:transfer :full`) gets a reference or a
  copy of its own."
  [signal {:keys [marshal table ffi transfer ref]}]
  (case marshal
    :boolean tapi/->gboolean
    :enum    #(tapi/->enum table %)
    :flags   #(tapi/->flags table %)
    :object  (if (= :full transfer)
               #(tapi/->ptr (some-> % own/ref!))
               #(tapi/->ptr (obj/ptr %)))
    :record  #(tapi/->ptr (boxed/ptr %))
    ;; a handle or a Clojure value; C only borrows a transfer=none result,
    ;; and nothing would free one made here
    :variant (if (= :full transfer)
               variant/dup
               #(if (or (nil? %) (variant/variant? %))
                  (tapi/->ptr (variant/ptr %))
                  (bad-return! signal "a GIVariant or nil: C borrows the result" %)))
    (:string :string-owned)
    (if (= :full transfer)
      #(if (or (nil? %) (string? %)) (tapi/->ptr (some-> % g-strdup)) (bad-return! signal "a string or nil" %))
      ;; C neither frees nor copies it: a copy that lives on
      #(if (or (nil? %) (string? %)) (tapi/intern-string %) (bad-return! signal "a string or nil" %)))
    ;; a raw pointer (GskRenderNode, GParamSpec); C taking ownership gets a
    ;; reference of its own, from the type's ref function
    :fundamental (if (= :full transfer)
                   #(if (nil? %) 0 (ref %))
                   tapi/->ptr)
    ;; a plain number, or nothing for void: the handler's own value is ignored
    :none    (case ffi
               :void (constantly nil)
               (:float :double) #(if (number? %) (double %) (bad-return! signal "a number" %))
               #(if (integer? %) % (bad-return! signal "an integer" %)))
    identity))

(defn- array-reader
  "For an :array argument {:elem descr :length i}: a function of all the
  signal's C arguments answering a vector. Without :length the array ends
  in NULL. The array and its elements are C's, borrowed for the emission."
  [i {:keys [elem length]}]
  (let [conv (if (= :string (:marshal elem)) tapi/peek-string (arg-converter elem))
        at   (fn [p k] (ffi/read p :pointer (* (ffi/sizeof :pointer) k)))]
    (fn [cargs]
      (let [p (nth cargs i)]
        (cond
          (ffi/null? p) []
          length        (mapv #(conv (at p %)) (range (nth cargs length)))
          :else         (loop [k 0 acc []]
                          (let [e (at p k)]
                            (if (ffi/null? e) acc (recur (inc k) (conj acc (conv e)))))))))))

(defn- array-handler-fn
  "handler-fn for a signal with an :array argument, whose length is another
  argument, marked :hidden, that `f` does not get."
  [h signal descrs ret f]
  (let [out   (result-converter signal ret)
        zero  (zero-for (:ffi ret))
        reads (into [] (keep-indexed
                        (fn [i d]
                          (case (:marshal d)
                            :hidden nil
                            :array  (array-reader i d)
                            (let [c (arg-converter d)] (fn [cargs] (c (nth cargs i)))))))
                    descrs)]
    (fn [_ & more]
      (try
        (let [cargs (vec more)]
          (out (apply f h (mapv #(% cargs) reads))))
        (catch Exception e
          (try (@on-error signal e) (catch Exception _ nil))
          zero)))))

(defn- handler-fn
  "The function the callable calls: takes the instance and the signal's C
  arguments, calls `f` with handle `h` and the converted arguments, and
  converts the result. Fixed arities up to four arguments, so an emission
  allocates no argument lists. `h` is the instance's canonical handle:
  capturing it is safe, since the handle owns this function (a cycle the
  collector frees, see tapi.ownership)."
  [h signal descrs ret f]
  (let [[c0 c1 c2 c3 :as cs] (mapv arg-converter descrs)
        out  (result-converter signal ret)
        zero (zero-for (:ffi ret))
        fail (fn [e]
               (try (@on-error signal e) (catch Exception _ nil))
               zero)]
    (case (count cs)
      0 (fn [_] (try (out (f h)) (catch Exception e (fail e))))
      1 (fn [_ a] (try (out (f h (c0 a))) (catch Exception e (fail e))))
      2 (fn [_ a b] (try (out (f h (c0 a) (c1 b))) (catch Exception e (fail e))))
      3 (fn [_ a b c] (try (out (f h (c0 a) (c1 b) (c2 c))) (catch Exception e (fail e))))
      4 (fn [_ a b c d] (try (out (f h (c0 a) (c1 b) (c2 c) (c3 d))) (catch Exception e (fail e))))
      (fn [_ & more]
        (try (out (apply f h (map #(%1 %2) cs more)))
             (catch Exception e (fail e)))))))

(declare connect-by-name!)

(defn connect!
  "Connects `f` to `signal` on `obj`, by name (a keyword or a string; a
  detailed name is a string, \"notify::label\"), with the arguments and
  result converted from the signal's own types:

      (connect! row :saved (fn [row path] ...))

  f gets the instance's handle and the signal's arguments, converted as
  tapi.value converts values; what f returns goes back to the emitter,
  checked against the signal's return type. An exception, or a result that
  does not suit, goes to `on-error`, and the emitter gets 0. Returns GLib's
  handler id. Works for any signal; the generated `connect-x!` functions
  are the faster way to a library's.

  With a descriptor, connects `f` to `signal` on `obj`, a handle or a raw pointer (a raw pointer
  gets a pinned handle: it is never collected). The descriptor describes the
  signal and is built with the `sig` macro:

      (sig {:args [{:ffi :int :marshal :boolean}] :ret {:ffi :void :marshal :none}})

  (enum and flags descriptors also carry `:table`, see tapi.core/enum-table;
  instance and user_data are implicit). f is called with the instance's
  handle followed by the signal's arguments; GObject arguments arrive as
  handles too (borrowed from C, so through `acquire`), an array of objects
  or strings as a vector (`{:ffi :pointer :marshal :array :elem {...}
  :length i}`, argument i being its length, marked `:hidden`), and a `:param-name`
  argument (notify's GParamSpec) as the property's name, a keyword. f's
  result goes back to C converted by `:ret`; for a void signal it is
  ignored. If f throws, or returns something C cannot take (nil for a gint
  status), the exception is reported to the `on-error` function and C gets
  a zero result; an exception never crosses into C. Returns GLib's handler
  id."
  ([obj signal f] (connect-by-name! obj signal f))
  ([obj signal {:keys [args ret callable]} f]
  (when-not callable
    (throw (ex-info (str "the descriptor for " signal " has no :callable: build it with tapi.signal/sig")
                    {:type :tapi/bad-signal-descriptor :signal signal})))
  (let [h        (own/handle-of obj)
        id       (swap! next-id inc)
        make     (if (some #(= :array (:marshal %)) args) array-handler-fn handler-fn)
        handler  {:id id :fn (make h signal (vec args) ret f)}]
    (swap! (obj/handlers h) conj handler)           ; the handle owns the handler
    (swap! registry assoc id {:ref (java.lang.ref.WeakReference. handler)
                              :owner (java.lang.ref.WeakReference. h)})
    (g-signal-connect-data (obj/ptr h) signal callable id destroy-notify 0))))

(defn disconnect!
  "Disconnects a handler by the id `connect!` returned."
  [obj handler-id]
  (g-signal-handler-disconnect (obj/ptr obj) handler-id))

;; ---------------------------------------------------------------------------
;; Signals by name: new!, connect! without a descriptor, emit!
;;
;; Their handlers are GClosures with one marshaller for every signal, which
;; gets the arguments as GValues that say what they hold, as tapi.template's
;; do. So nothing about a signal has to be known when the code is compiled.

(ffi/defcfn ^:private signal-newv "g_signal_newv"
  [:string :size_t :uint :pointer :pointer :pointer :pointer :size_t :uint :pointer] :uint)
(ffi/defcfn ^:private signal-lookup "g_signal_lookup" [:string :size_t] :uint)
(ffi/defcfn ^:private signal-parse-name "g_signal_parse_name"
  [:string :size_t :pointer :pointer :int] :int)
(ffi/defcfn ^:private signal-query "g_signal_query" [:uint :pointer] :void)
(ffi/defcfn ^:private signal-emitv "g_signal_emitv" [:pointer :uint :uint :pointer] :void)
(ffi/defcfn ^:private signal-connect-closure-by-id "g_signal_connect_closure_by_id"
  [:pointer :uint :uint :pointer :int] :ulong)
(ffi/defcfn ^:private closure-new "g_closure_new_simple" [:uint :pointer] :pointer)
(ffi/defcfn ^:private closure-set-marshal "g_closure_set_marshal" [:pointer :pointer] :void)
(ffi/defcfn ^:private closure-add-finalize "g_closure_add_finalize_notifier"
  [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private value-init "g_value_init" [:pointer :size_t] :pointer)
(ffi/defcfn ^:private value-unset "g_value_unset" [:pointer] :void)
(ffi/defcfn ^:private type-name "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)

(def ^:private value-size (ffi/sizeof abi/value))
(def ^:private type-none 4)
(def ^:private type-object 80)
(def ^:private run-last 2)                ; G_SIGNAL_RUN_LAST
(def ^:private static-scope 1)            ; G_SIGNAL_TYPE_STATIC_SCOPE, on a param type

;; The types a signal's arguments and result are given as, besides any GType
(def ^:private type-keywords
  {:boolean 20 :int 24 :uint 28 :int64 40 :double 60 :string 64 :object type-object})

(defn- bad-signal! [msg data]
  (throw (ex-info msg (merge {:type :tapi/bad-signal} data))))

(defn- signal-type
  "The GType for `x`, an argument or the result of signal `nm` of `tn`: a
  keyword of `type-keywords`, a GType, or a class from tapi.class/defclass."
  [tn nm x]
  (let [t (cond (keyword? x) (type-keywords x)
                (map? x)     (:gtype x)
                (pos-int? x) x)]
    (when-not (and t (value/convertible? t))
      (bad-signal! (str tn "::" nm ": " (pr-str x) " is not a type a signal can take; expected one of "
                        (str/join " " (sort (keys type-keywords)))
                        ", or a GType ((file/gtype)) or a class made with defclass")
                   {:signal (keyword nm) :value x}))
    t))

(defn- class-gtype
  "The GType of the class structure `klass`, as :class-init is given it."
  [klass]
  (when (and (integer? klass) (>= klass 65536))
    (ffi/read klass :size_t abi/class-type)))

(defn new!
  "Makes signal `name` (a keyword) of the class `klass`, as C does in
  class_init with g_signal_new, and answers its id. Call it from
  `:class-init` (tapi.class/defclass), with the class it is given:

      (class/defclass TodoRow
        {:parent     (box/gtype)
         :class-init (fn [klass]
                       (signal/new! klass :saved {:args [:string]})
                       (signal/new! klass :close-attempt {:args [:int] :ret :boolean}))})

      (signal/connect! row :saved (fn [row path] ...))
      (signal/emit! row :saved \"/tmp/todo.txt\")           ; => nil
      (signal/emit! row :close-attempt 3)                   ; => what the handlers said

  `spec`:

      :args  the arguments' types, a vector; none when left out
      :ret   the type of what handlers answer; nothing when left out

  A type is one of :boolean :int :uint :int64 :double :string :object, or
  a GType ((file/gtype), an enum's or a boxed type's included), or a class
  made with defclass. Handlers run after the class's own, as with
  G_SIGNAL_RUN_LAST. With `:ret :boolean` the first handler answering true
  stops the emission (g_signal_accumulator_true_handled, as GTK's own
  signals do); otherwise the last handler's answer is the result.
  Subclasses inherit the signal."
  [klass name {:keys [args ret] :as spec}]
  (let [g  (class-gtype klass)
        tn (if g (type-name g) "new!")
        nm (when (or (keyword? name) (string? name)) (tapi/->name name))]
    (when-not g
      (bad-signal! (str "new! needs a class structure (the klass :class-init is given), got "
                        (pr-str klass))
                   {:value klass}))
    (when-not (and nm (re-matches #"[a-z][a-z0-9-]*" nm))
      (bad-signal! (str tn ": signal " (pr-str name) " is not a GObject signal name"
                        " (lowercase letters, digits and -, starting with a letter)")
                   {:signal name}))
    (when-not (map? spec)
      (bad-signal! (str tn "::" nm ": the spec must be a map, {:args [:string]}, got " (pr-str spec))
                   {:signal (keyword nm)}))
    (when-let [bad (seq (remove #{:args :ret} (keys spec)))]
      (bad-signal! (str tn "::" nm ": unknown keys " (str/join " " bad)
                        "; a signal takes :args and :ret")
                   {:signal (keyword nm)}))
    (when-not (or (nil? args) (vector? args))
      (bad-signal! (str tn "::" nm ": :args must be a vector of types, got " (pr-str args))
                   {:signal (keyword nm)}))
    (when-not (zero? (signal-lookup nm g))
      (bad-signal! (str tn "::" nm " is a signal of " tn " or its ancestors already")
                   {:signal (keyword nm)}))
    (let [ts    (mapv #(signal-type tn nm %) args)
          rt    (if (nil? ret) type-none (signal-type tn nm ret))
          accu  (if (= rt (type-keywords :boolean))
                  (ffi/find-symbol "g_signal_accumulator_true_handled")
                  0)
          types (ffi/alloc (max 1 (* (count ts) (ffi/sizeof :size_t))))]
      (try
        (doseq [[i t] (map-indexed vector ts)]
          (ffi/write types :size_t t (* i (ffi/sizeof :size_t))))
        (let [id (signal-newv nm g run-last 0 accu 0 0 rt (count ts) types)]
          (when (zero? id)
            (bad-signal! (str tn "::" nm ": GLib refused the signal") {:signal (keyword nm)}))
          id)
        (finally (ffi/free types))))))

(defn- describe [{:keys [param-types return-type]} n]
  (str "(" (str/join ", " (map #(type-name (bit-and-not % static-scope))
                                          (for [i (range n)]
                                            (ffi/read param-types :size_t (* i (ffi/sizeof :size_t))))))
       ")" (when-not (= type-none return-type) (str " -> " (type-name return-type)))))

(defn- find-signal
  "[id detail query] of signal `signal` (a keyword or string, maybe
  detailed) of the object at `p`; throws when it has none of that name."
  [p signal]
  (let [it  (obj/instance-gtype p)
        nm  (tapi/->name signal)
        out (ffi/alloc 8)]
    (try
      (when (or (nil? nm) (zero? (signal-parse-name nm it out (+ out 4) 0)))
        (bad-signal! (str (type-name it) " has no signal " (pr-str signal))
                     {:type :tapi/unknown-signal :object (type-name it) :signal signal}))
      (let [id (ffi/read out :uint32 0)
            q  (ffi/alloc abi/signal-query)]
        (try
          (signal-query id q)
          [id (ffi/read out :uint32 4) (ffi/read q abi/signal-query)]
          (finally (ffi/free q))))
      (finally (ffi/free out)))))

(defn- param-type [{:keys [param-types]} i]
  (bit-and-not (ffi/read param-types :size_t (* i (ffi/sizeof :size_t))) static-scope))

(defn- closure-handler
  "The function the marshaller calls for a handler `f` of handle `h`:
  takes the GValues and answers into `ret`."
  [h signal f]
  (fn [ret n params]
    (try
      (let [args (mapv #(value/read (+ params (* % value-size))) (range 1 n))
            r    (apply f h args)]
        ;; a void signal's return value is NULL, or holds no type
        (when-not (ffi/null? ret)
          (let [t (ffi/read ret :size_t abi/value-type)]
            (when-not (zero? t)
              (value/check! t r (fn [expected & _]
                                      (bad-return! signal expected r)))
              (value/write! ret r)))))
      (catch Exception e
        (try (@on-error signal e) (catch Exception _ nil))))
    nil))

(defonce ^:private marshal
  ;; GClosureMarshal; the closure's data is the handler's id
  (ffi/foreign-callable
   (fn [closure ret n params _hint _data]
     (when-let [f (lookup (ffi/read closure :size_t abi/closure-data))]
       (f ret n params))
     nil)
   [:pointer :pointer :uint :pointer :pointer :pointer] :void :collect-safe))

(defn- connect-by-name! [obj signal f]
  (let [h        (own/handle-of obj)
        [sid detail q] (find-signal (obj/ptr h) signal)
        sname    (str (type-name (:itype q)) "::" (ffi/ptr->string (:signal-name q)))
        id       (swap! next-id inc)
        handler  {:id id :fn (closure-handler h sname f)}
        closure  (closure-new abi/closure-size id)]
    (swap! (obj/handlers h) conj handler)           ; the handle owns the handler
    (swap! registry assoc id {:ref (java.lang.ref.WeakReference. handler)
                              :owner (java.lang.ref.WeakReference. h)})
    (closure-set-marshal closure marshal)
    (closure-add-finalize closure id destroy-notify)
    (signal-connect-closure-by-id (obj/ptr h) sid detail closure 0)))

(defn emit!
  "Emits `signal` (a keyword or string, maybe detailed) on `obj` with
  `args`, as g_signal_emit_by_name does, and answers what the handlers
  answered (nil for a signal with no result). The arguments are checked
  against the signal's types before anything reaches C."
  [obj signal & args]
  (let [p   (obj/ptr obj)
        _   (when (nil? p)
              (throw (ex-info "emit! needs a GObject handle or pointer, got nil"
                              {:type :tapi/not-an-object :value nil})))
        [sid detail q] (find-signal p signal)
        {:keys [n-params return-type]} q
        sname (str (type-name (:itype q)) "::" (ffi/ptr->string (:signal-name q)))
        args  (vec args)]
    (when-not (= n-params (count args))
      (bad-signal! (str sname " takes " n-params (if (= 1 n-params) " argument " " arguments ")
                        (describe q n-params) ", got " (count args))
                   {:type :tapi/bad-signal-arguments :signal signal :args args}))
    (doseq [i (range n-params)]
      (value/check! (param-type q i) (nth args i)
                        (fn [expected & [data got]]
                          (throw (ex-info (str "Cannot emit " sname ": argument " (inc i)
                                               " must be " expected ", got "
                                               (or got (pr-str (nth args i))))
                                          (merge {:type :tapi/bad-signal-arguments :signal signal
                                                  :index i :value (nth args i)}
                                                 data))))))
    (let [vs  (ffi/alloc (* (inc n-params) value-size))   ; zeroed, as g_value_init requires
          ret (when-not (= type-none return-type) (ffi/alloc abi/value))
          at  #(+ vs (* % value-size))]
      (try
        (value-init (at 0) (obj/instance-gtype p))
        (value/write! (at 0) obj)
        (doseq [i (range n-params)]
          (value-init (at (inc i)) (param-type q i))
          (value/write! (at (inc i)) (nth args i)))
        (when ret (value-init ret return-type))
        (signal-emitv vs sid detail (or ret 0))
        (when ret (value/read ret))
        (finally
          (doseq [i (range (inc n-params))]
            (when-not (zero? (ffi/read (at i) :size_t abi/value-type))
              (value-unset (at i))))
          (ffi/free vs)
          (when ret
            (when-not (zero? (ffi/read ret :size_t abi/value-type)) (value-unset ret))
            (ffi/free ret)))))))
