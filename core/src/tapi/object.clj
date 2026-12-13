(ns tapi.object
  "The handle for a GObject.

  There is one canonical GIObject per live object (see tapi.ownership), so
  `identical?` works between handles for the same object. A handle owns the
  object's *toggle reference* and the signal handlers connected through it,
  and is released when the handle is garbage collected.

  Generated functions accept either a GIObject or a raw pointer. A raw pointer
  is an interop escape hatch and is always treated as borrowed: nothing
  releases it.

  A handle also records its object's GType (`gtype`), which never changes.
  Generated functions check their object arguments with `checked-ptr` and a
  `type-check` per expected type. Needs libgobject-2.0 declared under
  :jolt/native."
  (:require [jolt.ffi :as ffi]
            [tapi.abi :as abi]))

;; (f handle key not-found throw?): a template child by name. tapi.class
;; sets it, as only it knows the classes.
(defonce ^:no-doc find-child (atom nil))

(defprotocol ^:private Stateful
  (-state [h] "The state atom, or nil.")
  (-state! [h make] "The state atom, made with (make) the first time."))

;; `state` is the atom of an object whose class is defined in Clojure
;; (tapi.class), made when first asked for. Like `handlers`, it lives in the
;; handle, so a state that refers back to its own object is collected with
;; it instead of being rooted by a global table.
;;
;; `(:greeting self)` is the child `greeting` of an instance whose class has
;; a template, and throws for a name that is none, a typo.
(deftype GIObject [ptr arena id handlers gtype ^:volatile-mutable state]
  Stateful
  (-state [_] state)
  (-state! [_ make]
    (or state (let [a (make)] (set! state a) a)))
  clojure.lang.ILookup
  (valAt [this k] (when-let [f @find-child] (f this k nil true)))
  (valAt [this k not-found] (if-let [f @find-child] (f this k not-found false) not-found))
  Object
  (equals [this o] (and (instance? GIObject o) (= ptr (.-ptr o))))
  (hashCode [this] (hash ptr))
  (toString [this] (str "#GIObject[0x" (Long/toHexString ptr) "]")))

(defn object?
  "True for a GIObject handle (not a raw pointer)."
  [x]
  (instance? GIObject x))

(defn ptr
  "The raw pointer behind a handle. Accepts a GIObject, a raw pointer (an
  integer) or nil, and answers nil for nil."
  [x]
  (cond
    (nil? x)     nil
    (object? x)  (.-ptr x)
    (integer? x) x
    :else (throw (ex-info (str "Not a GObject handle or pointer: " (pr-str x))
                          {:type :tapi/not-an-object :value x}))))

(defn id
  "The handle's unique id. It pairs the handle with its toggle reference."
  [h]
  (.-id h))

(defn handlers
  "Atom holding the signal handlers owned by this handle. Keeping them here,
  not in a global table, lets a handle and the closures that capture it be
  collected together."
  [h]
  (.-handlers h))

(defn state
  "The state atom of `h`, made with (make) the first time it is asked for;
  see tapi.class. Without `make`, nil until then."
  ([h] (-state h))
  ([h make] (-state! h make)))

;; ---------------------------------------------------------------------------
;; Type checks

(ffi/defcfn ^:private g-type-from-name "g_type_from_name" [:string] :size_t)
(ffi/defcfn ^:private g-type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private g-type-name "g_type_name" [:size_t] :string)

(def ^:private min-pointer
  ;; Linux never maps the first 64 KiB (vm.mmap_min_addr), so a smaller
  ;; integer is a mistake (a count passed as a widget), not an object.
  65536)

(defn- pointer-like? [x]
  (and (integer? x) (>= x min-pointer)))

(defn current-gtype
  "The GType the GObject at raw pointer `p` has now: G_TYPE_FROM_INSTANCE,
  the first field of its class, which is the instance's first field. While
  GLib runs the instance_init of a parent class, that is the parent."
  [p]
  (ffi/read (ffi/read p :pointer abi/instance-class) :size_t abi/class-type))

;; instance pointer -> the GType it is being made as. A handle made while a
;; parent class builds its template is of that type already.
(defonce ^:no-doc initializing (atom {}))

(defn instance-gtype
  "The GType of the GObject at raw pointer `p`."
  [p]
  (or (get @initializing p) (current-gtype p)))

(defprotocol ^:private Remember
  (remember! [c g ok?] "Records the answer for GType g."))

;; One per expected type, shared by every function that checks for it.
;; `last` is the GType most recently accepted for the first time: code
;; mostly passes one concrete type to a function, so most checks are one
;; identical? test (GTypes are fixnums on 64-bit Linux). `known` answers
;; the others with one map lookup, and writes nothing: switching `last` on
;; every alternation cost more than the lookup it saved.
(deftype TypeCheck [type-name label ^:volatile-mutable last ^:volatile-mutable known]
  Remember
  (remember! [_ g ok?]
    (set! known (assoc known g ok?))
    (when ok? (set! last g))
    ok?))

(defonce ^:private type-checks (atom {}))   ; type-name keyword -> TypeCheck

(defn type-check
  "The check for GType name `type-name` (a keyword, :GtkButton), with `label`
  (\"Gtk.Button\") for messages. Generated namespaces hold one per type they
  check. Answers the same instance for the same name."
  [type-name label]
  (or (get @type-checks type-name)
      (get (swap! type-checks (fn [m] (if (m type-name) m
                                          (assoc m type-name (TypeCheck. type-name label 0 {})))))
           type-name)))

(defn- accepts? [c g]
  (let [r (get (.-known c) g)]
    (if (nil? r)
      (let [want (g-type-from-name (name (.-type-name c)))]
        ;; an unregistered type has no instances, so nothing is one
        (remember! c g (and (not (zero? want)) (not (zero? (g-type-is-a g want))))))
      r)))

(defn checked-ptr
  "The raw pointer behind `x` if it is an instance of the type `c` checks
  for (`type-check`): that type, a subclass, or an implementation of it (an
  interface). nil for anything else, nil included, so the caller can say what
  was wrong.

  `x` is a handle or a raw pointer. A raw pointer is read to find its GType,
  so it must point at a live GObject: that cannot be validated. An integer
  below 64 KiB is never one."
  [x c]
  (if (instance? GIObject x)
    (let [g (.-gtype x)]
      (when (or (identical? g (.-last c)) (accepts? c g))
        (.-ptr x)))
    (when (and (pointer-like? x) (accepts? c (instance-gtype x)))
      x)))

(defn type-label
  "The label of check `c`, for messages."
  [c]
  (.-label c))

(defn type-name
  "The GType name of the object behind a handle or raw pointer (\"GtkWindow\"),
  or nil for anything else. For messages."
  [x]
  (cond (instance? GIObject x) (g-type-name (.-gtype x))
        (pointer-like? x)      (g-type-name (instance-gtype x))))

;; ---------------------------------------------------------------------------
;; Classes that cannot be derived from

(defonce ^:private final-types (atom #{}))   ; GType name keywords

(defn final-type!
  "Records that GType name `type-name` (a keyword, :GtkLabel) cannot be
  derived from: its library declares it final, with no public class
  structure, though GLib may not flag it so. Generated namespaces call this
  when loaded."
  [type-name]
  (swap! final-types conj type-name)
  nil)

(defn final-type?
  "True if `type-name` (a keyword) was recorded with `final-type!`."
  [type-name]
  (contains? @final-types type-name))

;; ---------------------------------------------------------------------------
;; Keeping handles reachable across a C call

(defonce ^:private never (atom nil))   ; no argument is ever this

(defn- kept! [] (throw (ex-info "tapi.object/keep-alive: unreachable" {})))

(defn keep-alive
  "Answers `ret`, the result of a C call, after using the handles given:
  written around the call, it keeps them reachable until the call returns.

  Generated code passes the call its arguments' raw pointers, so without
  this nothing uses a handle once its pointer is read. If C takes a
  reference to the object during the call, GObject's toggle notification
  runs Clojure code, where a collection may run: a handle no longer used
  would be collected right there, before the notification could root it,
  and the object would lose its handle (and its signal handlers) while C
  holds it. The comparison is with an object no argument can be, so it is
  never true but cannot be dropped."
  ([ret a] (if (identical? a never) (kept!) ret))
  ([ret a b] (if (or (identical? a never) (identical? b never)) (kept!) ret))
  ([ret a b c] (if (or (identical? a never) (identical? b never) (identical? c never)) (kept!) ret))
  ([ret a b c & more]
   (if (or (identical? a never) (identical? b never) (identical? c never)
           (some #(identical? % never) more))
     (kept!)
     ret)))
