(ns tapi.core
  "Runtime support for generated bindings. Needs libglib-2.0 declared under
  :jolt/native in deps.edn.

  Generated code stays small and declarative; everything that needs a decision
  (how a gboolean becomes true/false, who frees a returned string, what a
  GError turns into) lives here, so it can be fixed in one place."
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.object :as obj]))

;; ---------------------------------------------------------------------------
;; Native libraries are declared in deps.edn under :jolt/native, and Jolt loads
;; them before any namespace is required. glib is needed by this namespace.

(ffi/defcfn ^:private g-free "g_free" [:pointer] :void)
(ffi/defcfn ^:private g-strfreev "g_strfreev" [:pointer] :void)
(ffi/defcfn ^:private g-error-free "g_error_free" [:pointer] :void)
(ffi/defcfn ^:private g-quark-to-string "g_quark_to_string" [:uint32] :string)
(ffi/defcfn ^:private g-strdup "g_strdup" [:string] :pointer)

;; ---------------------------------------------------------------------------
;; Values

(defn ->gboolean
  "Clojure truthiness to C. Jolt's :bool rejects numbers on purpose, and GLib's
  gboolean is an int, so we convert here."
  [x]
  (if x 1 0))

(defn gboolean->bool [n]
  (not (zero? n)))

(defn ->ptr
  "nil becomes NULL; pointers pass through."
  [x]
  (if (nil? x) 0 x))

(defn ptr->obj
  "NULL becomes nil, so nullable returns are falsey in Clojure."
  [p]
  (if (ffi/null? p) nil p))

(defn take-string
  "Reads a C string we own (transfer=full) and frees it."
  [p]
  (when-not (ffi/null? p)
    (try
      (ffi/ptr->string p)
      (finally (g-free p)))))

(defn peek-string
  "Reads a C string we do not own (transfer=none): a copy, nil for NULL."
  [p]
  (when-not (ffi/null? p)
    (ffi/ptr->string p)))

(defn call-with-cstring
  "Calls (f ptr) with `s` as a NUL-terminated C string, or NULL when s is nil.
  Jolt's :string argument type does not accept nil, so nullable string
  parameters are bound as :pointer and go through here."
  [s f]
  (if (nil? s)
    (f 0)
    (let [p (ffi/string->ptr s)]
      (try
        (f p)
        (finally (ffi/free p))))))

;; ---------------------------------------------------------------------------
;; String arrays (char**: GStrv, argv)

(defn strings?
  "Whether `x` can be passed as a string array: a collection of strings
  (not a map, not one string)."
  [x]
  (and (coll? x) (not (map? x)) (every? string? x)))

(defn read-strv
  "A NULL-terminated char** as a vector of strings; nil for NULL. Borrowed:
  nothing is freed (transfer=none)."
  [p]
  (when-not (ffi/null? p)
    (loop [i 0 acc []]
      (let [s (ffi/read p :pointer (* abi/pointer-size i))]
        (if (ffi/null? s) acc (recur (inc i) (conj acc (ffi/ptr->string s))))))))

(defn take-strv
  "Reads a char** we own along with its strings (transfer=full) and frees it
  with g_strfreev."
  [p]
  (when-not (ffi/null? p)
    (try
      (read-strv p)
      (finally (g-strfreev p)))))

(defn take-strv-container
  "Reads a char** whose array we own but whose strings we do not
  (transfer=container), and frees the array alone."
  [p]
  (when-not (ffi/null? p)
    (try
      (read-strv p)
      (finally (g-free p)))))

(ffi/defcfn ^:private g-list-free "g_list_free" [:pointer] :void)
(ffi/defcfn ^:private g-slist-free "g_slist_free" [:pointer] :void)

(defn take-list
  "A GList or GSList (`kind` :list or :slist) as a vector, each element's
  data pointer converted by `convert`. NULL is the empty list, so the answer
  is never nil. With `transfer` :container or :full the list is ours and is
  freed after reading; with :full the elements are ours too, and `convert`
  must take them (adopt an object, free a string). Both kinds start with
  `data` then `next`, so one walk reads either."
  [p kind transfer convert]
  (if (ffi/null? p)
    []
    (let [ptrs (loop [n p acc []]
                 (if (ffi/null? n)
                   acc
                   (recur (ffi/read n :pointer abi/pointer-size)
                          (conj acc (ffi/read n :pointer 0)))))]
      (try
        (mapv convert ptrs)
        (finally
          (when (#{:full :container} transfer)
            (if (= :slist kind) (g-slist-free p) (g-list-free p))))))))

(ffi/defcfn ^:private g-list-prepend "g_list_prepend" [:pointer :pointer] :pointer)
(ffi/defcfn ^:private g-slist-prepend "g_slist_prepend" [:pointer :pointer] :pointer)

(defn call-with-list
  "Calls (f list) with raw pointers `ptrs` as a GList or GSList (`kind`
  :list or :slist) that C borrows (transfer=none): the list is freed when f
  returns, the elements are not. No elements is NULL, GLib's empty list."
  [kind ptrs f]
  (let [slist? (= :slist kind)
        l      (reduce (fn [l p] (if slist? (g-slist-prepend l p) (g-list-prepend l p)))
                       0 (reverse ptrs))]
    (try
      (f l)
      (finally
        (when-not (ffi/null? l)
          (if slist? (g-slist-free l) (g-list-free l)))))))

(defn call-with-string-list
  "Calls (f list) with strings `xs` as a GList or GSList C borrows; the
  strings and the list are freed when f returns. nil is the empty list."
  [kind xs f]
  (let [ss (mapv #(ffi/string->ptr (str %)) xs)]
    (try
      (call-with-list kind ss f)
      (finally (run! ffi/free ss)))))

(declare bad-argument!)

(defn call-with-object-list
  "Calls (f list) with handles `xs` as a GList or GSList C borrows. Each
  element goes through `ptr-of` (tapi.object/checked-ptr with the element
  type's check), and the call is refused if one is not of that type: `fname`,
  `param` and `label` (the GType name) are for the error. nil is the empty
  list."
  [fname param label kind xs ptr-of f]
  (when-not (or (nil? xs) (and (coll? xs) (not (map? xs))))
    (bad-argument! fname param :objects label xs))
  (let [ps (mapv ptr-of xs)]
    (when (some nil? ps)
      (bad-argument! fname param :objects label xs))
    (call-with-list kind ps f)))

(defn take-string-array
  "Reads `n` strings from a char** returned with its length, and frees
  according to `transfer`: :full frees the strings and the array, :container
  the array alone, :none nothing."
  [p n transfer]
  (when-not (ffi/null? p)
    (let [ptrs (mapv #(ffi/read p :pointer (* abi/pointer-size %)) (range n))]
      (try
        (mapv #(when-not (ffi/null? %) (ffi/ptr->string %)) ptrs)
        (finally
          (when (= :full transfer) (run! g-free ptrs))
          (when (#{:full :container} transfer) (g-free p)))))))

(defn call-with-strv
  "Calls (f ptr) with `xs` as a NULL-terminated char**, or NULL when xs is
  nil. The array and its strings are freed when f returns, so C must not
  keep them (transfer=none). C functions that take a length as well get it
  from `count`; the NULL at the end does no harm there."
  [xs f]
  (if (nil? xs)
    (f 0)
    (let [ss  (mapv #(ffi/string->ptr (str %)) xs)
          arr (ffi/alloc (* abi/pointer-size (inc (count ss))))]
      (try
        (doseq [[i s] (map-indexed vector ss)] (ffi/write arr :pointer s (* abi/pointer-size i)))
        (ffi/write arr :pointer 0 (* abi/pointer-size (count ss)))
        (f arr)
        (finally
          (run! ffi/free ss)
          (ffi/free arr))))))

;; ---------------------------------------------------------------------------
;; Arrays of bytes: a byte-array on both sides; a string goes in as UTF-8

(defn bytes-like?
  "Whether `x` can be given to C as bytes: a byte-array or a string."
  [x]
  (or (bytes? x) (string? x)))

(defn- copy-bytes
  "[pointer count] of a C copy of `x`, with a zero after it that is not
  counted (for C that wants the end marked); NULL and 0 for nil. The
  caller frees it."
  [x]
  (if (nil? x)
    [0 0]
    (let [b (if (string? x) (.getBytes ^String x "UTF-8") x)
          n (count b)
          p (ffi/alloc (inc n))]
      (when (pos? n) (ffi/write-array p b))
      [p n])))

(defn call-with-bytes
  "Calls (f ptr n) with the bytes of `x` (see bytes-like?) in C memory,
  freed when f returns, so C must not keep them."
  [x f]
  (let [[p n] (copy-bytes x)]
    (try
      (f p n)
      (finally (when-not (ffi/null? p) (ffi/free p))))))

(defn call-keeping-bytes
  "Calls (f ptr n done) as call-with-bytes does, for a C function that
  reads the bytes until it calls its GAsyncReadyCallback: they are freed
  after that. `done` is `callback` with the freeing added, to give to C in
  its place; also when `callback` is nil, as C must tell when it is done."
  [x callback f]
  (let [[p n] (copy-bytes x)
        free! #(when-not (ffi/null? p) (ffi/free p))]
    (try
      (f p n (fn [& args]
               (try (when callback (apply callback args))
                    (finally (free!)))))
      (catch Throwable e
        (free!)          ; C was not called, or reported an error at once
        (throw e)))))

(defn take-bytes
  "`n` bytes at `p` as a byte-array, or those before the first zero when n
  is nil. Frees them unless `transfer` is :none. No bytes are an empty
  array, also from NULL; without a length, NULL is nil."
  [p n transfer]
  (if (ffi/null? p)
    (when n (byte-array 0))
    (try
      (let [n (or n (loop [i 0] (if (zero? (ffi/read p :uint8 i)) i (recur (inc i)))))]
        (if (zero? n) (byte-array 0) (ffi/read-array p n)))
      (finally (when-not (= :none transfer) (g-free p))))))

;; ---------------------------------------------------------------------------
;; Arrays of numbers, booleans, enums: any collection in, a vector out

(defn integers?
  "Whether `xs` is a collection of integers from `lo` to `hi`."
  [xs lo hi]
  (and (coll? xs) (every? #(and (integer? %) (<= lo % hi)) xs)))

(defn numbers?
  "Whether `xs` is a collection of numbers."
  [xs]
  (and (coll? xs) (every? number? xs)))

(defn call-with-array
  "Calls (f ptr n) with `xs`, each converted by `convert`, as a C array of
  `type`, with a zero after it that is not counted; NULL and 0 for nil.
  Freed when f returns, so C must not keep it."
  [type convert xs f]
  (if (nil? xs)
    (f 0 0)
    (let [vs   (mapv convert xs)
          n    (count vs)
          size (ffi/sizeof type)
          p    (ffi/alloc (* size (inc n)))]
      (try
        (dotimes [i n] (ffi/write p type (nth vs i) (* size i)))
        (f p n)
        (finally (ffi/free p))))))

(defn take-array
  "`n` elements of `type` at `p`, each converted by `convert`, as a vector,
  or those before the first zero when n is nil. Frees the array unless
  `transfer` is :none. No elements are [], also from NULL."
  [type convert p n transfer]
  (if (ffi/null? p)
    []
    (let [size (ffi/sizeof type)
          at   #(ffi/read p type (* size %))]
      (try
        (if n
          (mapv #(convert (at %)) (range n))
          (loop [i 0 acc []]
            (let [x (at i)]
              (if (zero? x) acc (recur (inc i) (conj acc (convert x)))))))
        (finally (when-not (= :none transfer) (g-free p)))))))

;; ---------------------------------------------------------------------------
;; Strings C keeps without owning

(defonce ^:private interned (atom {}))

(defn intern-string
  "A C copy of string `s` that lives as long as the process, the same one
  for equal strings; nil answers NULL. For a string result C neither frees
  nor copies (a GTranslateFunc's): there is no moment at which it could be
  freed, and the set of such strings (translations) is small."
  [s]
  (cond
    (nil? s) 0
    :else    (or (get @interned s)
                 (let [p (g-strdup s)]
                   (get (swap! interned #(if (contains? % s) % (assoc % s p))) s)))))

;; ---------------------------------------------------------------------------
;; Deprecated functions

(defonce ^:private warned (atom #{}))

(defonce on-deprecated
  (atom (fn [message]
          (binding [*out* *err*]
            (println (str "tapi: warning: " message))))))

(defn deprecated!
  "Reports `message` (\"gtk.widget/show! (gtk_widget_show) is deprecated
  since Gtk 4.10. ...\") through `on-deprecated`, once per process. Every
  generated function GIR marks deprecated calls it first. Reset
  `on-deprecated` to collect the messages, or to silence them."
  [message]
  (when-not (contains? @warned message)
    (when-not (contains? (first (swap-vals! warned conj message)) message)
      (@on-deprecated message)))
  nil)

;; ---------------------------------------------------------------------------
;; Argument errors

(defn- describe-value
  "`x` for an error message, with its kind where printing alone could
  mislead: \"6\" is a string, not the number 6."
  [x]
  (cond
    (nil? x)     "nil"
    (string? x)  (str "the string " (pr-str x))
    (keyword? x) (str "the keyword " x)
    (char? x)    (str "the character " (pr-str x))
    (or (number? x) (boolean? x)) (pr-str x)
    (or (map? x) (vector? x) (set? x) (seq? x)) (str "a collection, " (pr-str x))
    (obj/object? x) (str "a " (obj/type-name x) " handle")
    :else        (str x)))

(defn bad-argument!
  "Throws for an argument a generated function cannot pass to C. Generated
  code tests each argument inline (`integer?`, a range, `string?`, nil) and
  calls this only when the test fails, so a good call pays for the test
  alone. `check` says which test failed, `label` names the C or GIR type:

      :integer        gtk.box/new: spacing must be an integer (gint), got the string \"6\"
                      gtk.widget/set-margin-top!: margin must be at most
                        2147483647 (gint), got 2147483648
      :number         ... must be a number (gdouble), got nil
      :char           ... must be a character (gchar), got 97
      :string         ... must be a string, got nil
      :string-or-nil  ... must be a string or nil, got 5
      :not-nil        ... must be a GtkWidget, got nil
      :type           ... must be a GtkButton, got a GtkWindow handle
                      (also nil, a raw pointer of another type, a string ...)
      :strings        ... must be a collection of strings, got the string \"-v\"
      :strings-or-nil ... must be a collection of strings or nil, got 5
      :bytes          ... must be a byte-array or a string, got [1 2]
      :elements       ... must be a collection of integers from 0 to 255, got [\"a\"]
                      (both also -or-nil)
      :objects        ... must be a collection of GFile handles, got [\"a.txt\"]
      :function       ... must be a function (Gio.AsyncReadyCallback), got nil
      :function-or-nil ... must be a function (...) or nil, got 5
      :options        glib.functions.main/idle-add: opts must be nil or a map
                        with the keys :priority, got {:prio 1}

  ex-data is {:type :tapi/bad-argument :function .. :param .. :expected ..
  :value ..}; :expected is the part after \"must be\". An integer out of
  range adds `:min` and `:max`."
  ([f param check label x] (bad-argument! f param check label x nil nil))
  ([f param check label x lo hi]
   (let [range?   (and (= :integer check) (integer? x))
         expected (case check
                    :integer       (cond (not range?) (str "an integer (" label ")")
                                         (< x lo)     (str "at least " lo " (" label ")")
                                         :else        (str "at most " hi " (" label ")"))
                    :number        (str "a number (" label ")")
                    :char          (str "a character (" label ")")
                    :string        "a string"
                    :string-or-nil "a string or nil"
                    :strings        "a collection of strings"
                    :function       (str "a function (" label ")")
                    :function-or-nil (str "a function (" label ") or nil")
                    :options        (str "nil or a map with the keys " label)
                    :strings-or-nil "a collection of strings or nil"
                    :bytes          "a byte-array or a string"
                    :bytes-or-nil   "a byte-array, a string or nil"
                    :elements       (str "a collection of " label)
                    :elements-or-nil (str "a collection of " label ", or nil")
                    :objects        (str "a collection of " label " handles")
                    (:not-nil :type) (str "a " label))
         x*       (if (and (= :type check) (integer? x) (obj/type-name x))
                    (str "a pointer to a " (obj/type-name x))
                    (describe-value x))]
     (throw (ex-info (str f ": " param " must be " expected ", got " x*)
                     (cond-> {:type :tapi/bad-argument :function (symbol f) :param (keyword param)
                              :expected expected :value x}
                       range? (assoc :min lo :max hi)))))))

;; ---------------------------------------------------------------------------
;; GError

(defonce ^:private error-domains (atom {}))   ; domain string -> {code :g-io-error/cancelled}

(defn error-domain!
  "Names the errors of GError domain `domain` (\"g-io-error-quark\"): those
  of enum table `table`, as keywords in the namespace `prefix`
  (\"g-io-error\"). The generated `<lib>.errors` namespaces call this."
  [domain prefix table]
  (swap! error-domains assoc domain
         (update-vals (:<-c table) #(keyword prefix (name %))))
  nil)

(defn check-error!
  "`slot` is the GError** we passed to C. Throws ex-info when C set it.

      (ex-data e) => {:type :tapi/gerror :error :g-file-error/noent
                      :domain \"g-file-error-quark\" :code 4}

  :error is the C constant, G_FILE_ERROR_NOENT, with its prefix as the
  keyword's namespace. It is missing for a domain or a code Tapi has no
  name for, which still has :domain and :code. `<lib>.errors` lists them."
  [slot]
  (let [e (ffi/read slot :pointer)]
    (when-not (ffi/null? e)
      (let [{:keys [domain code message]} (ffi/read e abi/error)
            domain  (g-quark-to-string domain)
            message (ffi/ptr->string message)]
        (g-error-free e)
        (throw (ex-info message
                        (let [error (get-in @error-domains [domain code])]
                          (cond-> {:type :tapi/gerror :domain domain :code code}
                            error (assoc :error error)))))))))

;; ---------------------------------------------------------------------------
;; Names

(defn ->name
  "A property name or signal detail: a keyword or a string, as GObject wants
  it (GObject's canonical names are already kebab-case, so `:default-width`
  is \"default-width\"). nil stays nil."
  [x]
  (cond
    (nil? x)     nil
    (string? x)  x
    (keyword? x) (name x)
    :else (throw (ex-info (str "Not a property or detail name: " (pr-str x))
                          {:type :tapi/not-a-name :value x}))))

;; ---------------------------------------------------------------------------
;; Enums and flags
;;
;; Generated `<lib>.enums` namespaces hold one table per GIR enumeration or
;; bitfield. An enum value is a keyword, a flags value a set of keywords.
;; Integers are accepted going in (an escape hatch, and how a value newer than
;; the bindings is written) and come back out for values the table does not
;; know.

(defn enum-table
  "Table for one enumeration. `members` is [[:keyword value] ...] in GIR
  order; when two members share a value, the first names it on the way out."
  [c-type members]
  {:c-type c-type
   :->c    (into {} members)
   :<-c    (reduce (fn [m [k v]] (if (contains? m v) m (assoc m v k))) {} members)})

(defn- single-bit? [v] (and (pos? v) (zero? (bit-and v (dec v)))))

(defn flags-table
  "Table for one bitfield. Members whose value is one bit name that bit on
  the way out; the others (zero, masks, combinations) are accepted going in."
  [c-type members]
  (assoc (enum-table c-type members)
         :bits (vec (filter (fn [[_ v]] (single-bit? v)) members))))

(defn- edit-distance
  "Levenshtein distance between strings a and b."
  [a b]
  (peek
   (reduce (fn [prev ca]
             (reduce (fn [row [j cb]]
                       (conj row (min (inc (peek row))
                                      (inc (nth prev (inc j)))
                                      (+ (nth prev j) (if (= ca cb) 0 1)))))
                     [(inc (first prev))]
                     (map-indexed vector b)))
           (vec (range (inc (count b))))
           a)))

(defn did-you-mean
  "The keyword among `candidates` closest to `k` (a keyword or string), when
  it is close enough to be a likely misspelling: at most 2 edits, touching
  fewer than half of `k`'s characters. nil otherwise."
  [candidates k]
  (let [s     (name k)
        [d m] (first (sort (for [m candidates] [(edit-distance s (name m)) m])))]
    (when (and d (<= d 2) (< (* 2 d) (count s)))
      m)))

(defn- unknown-member [t k]
  (let [expected (vec (sort (keys (:->c t))))
        guess    (did-you-mean expected k)]
    (ex-info (str "No " (:c-type t) " value " k "; "
                  (if guess (str "did you mean " guess "? Expected") "expected")
                  " one of " (pr-str (seq expected)))
             (cond-> {:type :tapi/unknown-enum :enum (:c-type t) :value k :expected expected}
               guess (assoc :did-you-mean guess)))))

(defn- not-a-member [t x]
  (ex-info (str "Not a " (:c-type t) " value: " (pr-str x) "; expected one of "
                (pr-str (sort (keys (:->c t)))))
           {:type :tapi/unknown-enum :enum (:c-type t) :value x
            :expected (vec (sort (keys (:->c t))))}))

(defn ->enum
  "An enum value for C: a keyword from the table, or an integer as is."
  [t x]
  (cond
    (keyword? x) (or (get (:->c t) x) (throw (unknown-member t x)))
    (integer? x) x
    :else (throw (not-a-member t x))))

(defn enum->
  "The keyword for a C enum value, or the integer when the table has none."
  [t n]
  (get (:<-c t) n n))

(defn ->flags
  "A flags value for C: a collection of keywords (or integers), one keyword,
  an integer, or nil for none."
  [t x]
  (cond
    (nil? x)     0
    (integer? x) x
    (keyword? x) (->enum t x)
    (coll? x)    (reduce (fn [acc k] (bit-or acc (->enum t k))) 0 x)
    :else (throw (not-a-member t x))))

(defn flags->
  "The set of keywords for a C flags value. Bits the table does not name stay
  in the set as one integer, so nothing is lost."
  [t n]
  (let [[ks rest] (reduce (fn [[ks r] [k v]]
                            (if (zero? (bit-and r v)) [ks r] [(conj ks k) (bit-and-not r v)]))
                          [#{} n] (:bits t))]
    (if (zero? rest) ks (conj ks rest))))
