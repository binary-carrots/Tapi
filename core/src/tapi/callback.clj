(ns tapi.callback
  "Clojure functions passed to C as callbacks: a GAsyncReadyCallback, a
  GSourceFunc for a timeout, a sort function, a list box's widget factory.

  As with signals, one C function pointer serves every callback of the same
  C signature: generated namespaces build it at compile time with the `cb`
  macro, and C's user_data is a registry id, by which the pointer finds the
  Clojure function. Nothing is compiled at run time.

  How long the function stays registered follows the callback's GIR scope:

      :call      while the C call runs (a sort or foreach function)
      :async     until C calls it, once (a GAsyncReadyCallback)
      :notified  until C calls the GDestroyNotify it was given (a timeout,
                 a list box's sort function)
      :forever   for the life of the process

  A :notified callback given to a method of a GObject is owned by that
  object's handle, as signal handlers are: the registry reaches it only
  through a weak reference, so a function that captures its own widget is
  freed with the widget (see tapi.ownership). Any other callback is held by
  the registry until its scope ends. That includes a :notified callback of
  a function or constructor, such as g_timeout_add_full: it lives until C
  drops it (the source is removed), whatever it captures.

  If the function throws, the exception goes to `on-error` and C gets a
  zero result; an exception never crosses into C.

  One window is inherent to owning callbacks through handles. Once the
  collector reclaims an owner's handle, its callbacks are gone, but the
  object itself is released only when Jolt next drains reclaimed arenas
  (when an arena is created or allocated into). If C calls the callback in
  between, it gets a zero result. That happens only for an object nothing
  in C holds that C still calls: a list box dropped while still bound to a
  model the program keeps, which GTK reaches through the model's
  items-changed signal. A factory then answers NULL and GTK logs a
  critical. Unbind (`bind-model!` with nil) before dropping such an
  object. gjs has the same window.

  Needs libglib-2.0 declared under :jolt/native in deps.edn."
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.boxed :as boxed]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.signal :as signal]
            [tapi.value :as value]))

;; id -> {:fn f} (held here) or {:ref WeakReference<{:fn f}> :owner WeakReference<handle>}
(defonce ^:private registry (atom {}))
(defonce ^:private next-id (atom 0))

(defonce on-error
  (atom (fn [callback-type e]
          (binding [*out* *err*]
            (println (str "tapi.callback: " callback-type " callback threw: " (ex-message e)))))))

(defn callback-count
  "Number of callbacks currently registered, for diagnostics and tests."
  []
  (count @registry))

(defn unregister!
  "Forgets callback `id`. Safe to call twice."
  [id]
  (when-let [[old _] (swap-vals! registry dissoc id)]
    (when-let [owner (some-> (get-in old [id :owner]) (.get))]
      (swap! (obj/handlers owner) (fn [v] (filterv #(not= id (:callback %)) v))))))

(defn lookup
  "The function behind live callback `id`, or nil. Public because the
  pointers `cb` builds call it."
  [id]
  (when-let [e (get @registry id)]
    (or (:fn e) (:fn (some-> (:ref e) (.get))))))

(defonce destroy-notify
  ;; GDestroyNotify: void (*)(gpointer data); data is the callback's id
  (ffi/foreign-callable
   (fn [id] (unregister! id) nil)
   [:pointer] :void :collect-safe))

;; ---------------------------------------------------------------------------
;; Callables, one per C signature

(defonce ^:private callables (atom {}))   ; [c-args ret-ffi user-data] -> pointer

(defn cached-callable
  "The pointer for signature key `k`, made by `make` the first time.
  Public because `cb` expands to it."
  [k make]
  (or (get @callables k)
      (let [c (make)]
        (get (swap! callables #(if (% k) % (assoc % k c))) k))))

(defmacro cb
  "A callback descriptor: the literal map `m`,

      {:type \"Gio.AsyncReadyCallback\"
       :args [{:ffi :pointer :marshal :object} {:ffi :pointer :marshal :object}
              {:ffi :pointer :marshal :user-data}]
       :ret  {:ffi :void :marshal :none}}

  with the C function pointer for its signature added under :callable.
  :args are the C arguments in order; the one marked `:user-data` carries
  the registry id and is not passed to the Clojure function. Every :ffi
  must be a literal keyword: the pointer is built at compile time, once per
  signature."
  [m]
  (let [ffi-of  (fn [d]
                  (let [t (:ffi d)]
                    (when-not (keyword? t)
                      (throw (ex-info (str "tapi.callback/cb needs literal :ffi keywords, got " (pr-str t))
                                      {:type :tapi/bad-callback-descriptor :descriptor m})))
                    t))
        args    (:args m)
        ud      (first (keep-indexed (fn [i a] (when (= :user-data (:marshal a)) i)) args))
        _       (when-not ud
                  (throw (ex-info "tapi.callback/cb: no argument is marked :user-data"
                                  {:type :tapi/bad-callback-descriptor :descriptor m})))
        c-args  (mapv ffi-of args)
        ret-ffi (ffi-of (:ret m))
        params  (mapv #(symbol (str "p" %)) (range (count c-args)))
        others  (vec (concat (subvec params 0 ud) (subvec params (inc ud))))
        zero    (signal/zero-for ret-ffi)]
    `(assoc ~m :callable
            (cached-callable
             ~[c-args ret-ffi ud]
             (fn []
               (ffi/foreign-callable
                (fn ~params
                  (let [f# (lookup ~(nth params ud))]
                    (if f# (f# ~@others) ~zero)))
                ~c-args ~ret-ffi :collect-safe))))))

;; ---------------------------------------------------------------------------
;; Arrays and out arguments

(def ^:private value-size (ffi/sizeof abi/value))
(def ^:private pointer-size (ffi/sizeof :pointer))

(defn- element-reader
  "For array element descriptor `elem`: (fn [p i]) answering element i of
  the C array at p, which C lends for the call. Structs stored in the
  array are copied into handles of their own (:rec, their description),
  GValues read as Clojure values; other elements are pointers, converted
  as arguments are."
  [{:keys [marshal rec] :as elem}]
  (case marshal
    :value  (fn [p i] (value/read (+ p (* i value-size))))
    :string (fn [p i] (tapi/peek-string (ffi/read p :pointer (* i pointer-size))))
    (if rec
      (let [size (:size rec)]
        (if (pos? (:gtype rec))
          (fn [p i] (boxed/copy rec (+ p (* i size))))
          (fn [p i]
            (let [b (boxed/alloc rec)]
              (ffi/copy (+ p (* i size)) (boxed/ptr b) size)
              b))))
      (let [c (signal/arg-converter elem)]
        (fn [p i] (c (ffi/read p :pointer (* i pointer-size))))))))

(defn- array-reader
  "For :array argument descriptor `d` at position `i` of the arguments the
  handler gets: a function of those arguments answering a vector. Its
  length is the argument at position `n`; without one, the array ends in
  NULL (pointer elements only)."
  [i n {:keys [elem]}]
  (let [el (element-reader elem)]
    (fn [cargs]
      (let [p (nth cargs i)]
        (cond
          (ffi/null? p) []
          n             (mapv #(el p %) (range (nth cargs n)))
          :else         (loop [k 0 acc []]
                          (if (ffi/null? (ffi/read p :pointer (* k pointer-size)))
                            acc
                            (recur (inc k) (conj acc (el p k))))))))))

(defn- out-writer
  "For out argument descriptor `d` of callback type `type`: a function of
  the value f answers for it, converting it at once, that answers a
  function writing it to the pointer C passed (unless NULL). A GValue
  (:value) C allocated and initialised takes the value by its type."
  [type {:keys [inner]}]
  (if (= :value (:marshal inner))
    (fn [x] (fn [q] (when-not (ffi/null? q) (value/write! q x))))
    (let [c (signal/result-converter type inner)
          t (:ffi inner)]
      (fn [x]
        (let [v (c x)]
          (fn [q] (when-not (ffi/null? q) (ffi/write q t v))))))))

(defn- general-handler-fn
  "handler-fn for a callback with arrays (and their :hidden lengths) or out
  arguments. f gets the other arguments, an array as a vector; with out
  arguments, f answers a vector: C's result first unless void, then one
  value per out argument, in order."
  [{:keys [type args ret]} f once-id]
  (let [ud     (first (keep-indexed (fn [i a] (when (= :user-data (:marshal a)) i)) args))
        ;; positions in the arguments the handler gets, user_data left out
        pos    #(if (and ud (> % ud)) (dec %) %)
        descrs (vec (remove #(= :user-data (:marshal %)) args))
        reads  (into [] (keep-indexed
                         (fn [i d]
                           (case (:marshal d)
                             (:hidden :out) nil
                             :array (array-reader i (some-> (:length d) pos) d)
                             (let [c (signal/arg-converter d)] (fn [cargs] (c (nth cargs i)))))))
                     descrs)
        outs   (into [] (keep-indexed (fn [i d] (when (= :out (:marshal d)) [i (out-writer type d)])))
                     descrs)
        ;; numbers and pointers C reads after a failure: zeroed
        zeros  (into [] (keep-indexed (fn [i d] (when (and (= :out (:marshal d))
                                                           (not= :value (get-in d [:inner :marshal])))
                                                  [i (get-in d [:inner :ffi])])))
                     descrs)
        out    (signal/result-converter type ret)
        zero   (signal/zero-for (:ffi ret))
        void?  (= :void (:ffi ret))
        n      (+ (count outs) (if void? 0 1))
        fail   (fn [e]
                 (try (@on-error type e) (catch Exception _ nil))
                 zero)
        done   (if once-id #(unregister! once-id) (fn []))]
    (fn [& more]
      (let [cargs (vec more)]
        (try
          (let [r (apply f (mapv #(% cargs) reads))]
            (if (empty? outs)
              (out r)
              (let [rs (if (= 1 n) [r] r)]
                (when-not (and (sequential? rs) (= n (count rs)))
                  (throw (ex-info (str "the " type " callback must return a vector of " n
                                       " values, got " (pr-str r))
                                  {:type :tapi/bad-return :callback type :value r})))
                ;; all converted before any is written
                (let [ws (mapv (fn [[i w] x] [i (w x)]) outs (if void? rs (rest rs)))
                      rv (if void? nil (out (first rs)))]
                  (doseq [[i write] ws] (write (nth cargs i)))
                  rv))))
          (catch Exception e
            (doseq [[i t] zeros]
              (let [q (nth cargs i)]
                (when-not (ffi/null? q) (ffi/write q t (signal/zero-for t)))))
            (fail e))
          (finally (done)))))))

;; ---------------------------------------------------------------------------
;; Registration

(defn- handler-fn
  "The function the pointer calls with the C arguments other than
  user_data: converts them, calls `f`, converts its result. An :async
  callback unregisters itself after its one call."
  [{:keys [type args ret] :as d} f once-id]
  (if (some #(#{:array :out :hidden} (:marshal %)) args)
    (general-handler-fn d f once-id)
    (let [descrs (vec (remove #(= :user-data (:marshal %)) args))
          [c0 c1 c2 c3 :as cs] (mapv signal/arg-converter descrs)
          out    (signal/result-converter type ret)
          zero   (signal/zero-for (:ffi ret))
          fail   (fn [e]
                   (try (@on-error type e) (catch Exception _ nil))
                   zero)
          done   (if once-id #(unregister! once-id) (fn []))]
      (case (count cs)
        0 (fn [] (try (out (f)) (catch Exception e (fail e)) (finally (done))))
        1 (fn [a] (try (out (f (c0 a))) (catch Exception e (fail e)) (finally (done))))
        2 (fn [a b] (try (out (f (c0 a) (c1 b))) (catch Exception e (fail e)) (finally (done))))
        3 (fn [a b c] (try (out (f (c0 a) (c1 b) (c2 c))) (catch Exception e (fail e)) (finally (done))))
        4 (fn [a b c d] (try (out (f (c0 a) (c1 b) (c2 c) (c3 d))) (catch Exception e (fail e)) (finally (done))))
        (fn [& more]
          (try (out (apply f (map #(%1 %2) cs more)))
               (catch Exception e (fail e))
               (finally (done))))))))

(defn register!
  "Registers Clojure function `f` for descriptor `d` (built with `cb`) with
  GIR `scope`, and answers its id, the user_data to give C. `owner`, a
  handle or nil, owns a :notified callback (see the namespace docstring)."
  [d scope f owner]
  (let [id      (swap! next-id inc)
        handler {:callback id :fn (handler-fn d f (when (= :async scope) id))}]
    (if (and owner (= :notified scope) (obj/object? owner))
      (do (swap! (obj/handlers owner) conj handler)
          (swap! registry assoc id {:ref   (java.lang.ref.WeakReference. handler)
                                    :owner (java.lang.ref.WeakReference. owner)}))
      (swap! registry assoc id handler))
    id))

(defn with-callback
  "Calls (g id) with `f` registered for descriptor `d` and `scope`, `id`
  being the user_data to give C; with `f` nil, calls (g 0). A :call
  callback is unregistered when g returns; any callback is unregistered if
  g throws, since C then may never call it or its destroy notify. Generated
  functions call this around the C call."
  [d scope f owner g]
  (if (nil? f)
    (g 0)
    (let [id (register! d scope f owner)]
      (try
        (let [r (g id)]
          (when (= :call scope) (unregister! id))
          r)
        (catch Throwable e
          (unregister! id)
          (throw e))))))

(defn pointer
  "The C function pointer to pass for `f`: the descriptor's, or NULL when
  `f` is nil."
  [d f]
  (if (nil? f) 0 (:callable d)))

(defn destroy
  "The GDestroyNotify to pass for `f`: `destroy-notify`, or NULL when `f` is
  nil."
  [f]
  (if (nil? f) 0 destroy-notify))
