(ns tapi.names
  "Turns GObject identifiers into idiomatic Clojure names.

      gtk_window_set_title      ->  gtk.window/set-title!
      gtk_widget_get_visible    ->  gtk.widget/visible?
      gtk_widget_is_visible     ->  gtk.widget/is-visible?
      gtk_button_new_with_label ->  gtk.button/new-with-label
      AdwToolbarView            ->  adw.toolbar-view
      GLArea                    ->  gl-area

  (`new` is a Clojure special form only unqualified: `button/new` is an
  ordinary call, and `new` inside a generated namespace is never called.)

  Everything here is pure string manipulation, so the generator can be tested
  without touching GTK."
  (:require [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Case conversion

(defn- upper? [c] (and (char? c) (<= (int \A) (int c) (int \Z))))
(defn- lower? [c] (and (char? c) (<= (int \a) (int c) (int \z))))
(defn- digit? [c] (and (char? c) (<= (int \0) (int c) (int \9))))

;; Capitals C writes as one word: g_dbus_proxy_new, g_ipv6_tclass_message_new,
;; graphene_point3d_init, gtk_builder_cscope_new.
(def ^:private one-word
  [["DBus" "Dbus"] ["IPv" "Ipv"] ["3D" "3d"] ["CScope" "Cscope"] ["CClosure" "Cclosure"]])

(defn camel->kebab
  "\"ToolbarView\" -> \"toolbar-view\", \"GLArea\" -> \"gl-area\",
  \"SVGImage\" -> \"svg-image\", \"DBusProxy\" -> \"dbus-proxy\"."
  [s]
  (let [s (reduce (fn [s [from to]] (str/replace s from to)) s one-word)
        n (count s)]
    (loop [i 0
           out []]
      (if (= i n)
        (str/join out)
        (let [c    (nth s i)
              prev (nth s (dec i) nil)
              nxt  (nth s (inc i) nil)
              ;; boundary before an uppercase letter when:
              ;;   fooBar  (lower/digit -> upper)
              ;;   GLArea  (upper -> upper followed by lower)
              boundary? (and (upper? c)
                             prev
                             (or (lower? prev)
                                 (digit? prev)
                                 (and (upper? prev) (lower? nxt))))]
          (recur (inc i)
                 (cond-> out
                   boundary? (conj \-)
                   true      (conj (Character/toLowerCase ^char c)))))))))

(defn snake->kebab [s]
  (str/replace s "_" "-"))

;; ---------------------------------------------------------------------------
;; Namespaces

(defn ns-prefix
  "\"Gtk\" -> \"gtk\", \"GObject\" -> \"gobject\". Library namespaces are
  lower-cased rather than kebab-cased because that is how people write them."
  [gir-namespace]
  (str/lower-case gir-namespace))

(defn type-ns
  "Clojure namespace name for a GIR type: (type-ns \"Adw\" \"ToolbarView\")
  => \"adw.toolbar-view\"."
  [gir-namespace type-name]
  (str (ns-prefix gir-namespace) "." (camel->kebab type-name)))

;; ---------------------------------------------------------------------------
;; Callables
;;
;; Naming depends on what a function *does*, not just how its C name starts:
;;
;;   returns a boolean (getter/query)   x?        can-shrink?  visible?  has-focus?
;;                                                is-visible?  (is_ is kept)
;;   returns another value (getter)     x         label  child  title
;;   returns nothing, no out-params     verb!     set-label!  add-top-bar!  present!
;;   constructor                        new...    new  new-with-label
;;   anything else                      plain kebab-case, no decoration
;;
;; "Anything else" covers functions that return a value *and* have effects
;; (grab_focus returns a gboolean) or return data through out-params
;; (get_size_request), where a `?` or `!` would mislead.

(defn- return-type-name [callable]
  (get-in callable [:return :type :name]))

(defn- returns-none? [callable]
  (= "none" (return-type-name callable)))

(defn- returns-bool? [callable]
  (= "gboolean" (return-type-name callable)))

(defn- visible-params
  "The parameters a caller passes or gets back: without those GIR describes
  only by reference from another one (an array's length, a callback's
  user_data and destroy notify), which the generated function fills in."
  [callable]
  (let [ps     (:params callable)
        hidden (set (concat (keep #(get-in % [:type :length]) ps)
                            (keep :closure ps)
                            (keep :destroy ps)
                            (some-> (get-in callable [:return :type :length]) vector)))]
    (vec (keep-indexed (fn [i p] (when-not (hidden i) p)) ps))))

(defn- has-out-params? [callable]
  (boolean (some #(not= :in (:direction %)) (visible-params callable))))

(defn- command?
  "Does something and reports nothing back."
  [callable]
  (and (returns-none? callable)
       (not (has-out-params? callable))))

(defn- predicate?
  "A gboolean-returning query: is_x / has_x / can_x always, get_x when it
  takes no arguments (get_can_shrink, get_visible)."
  [callable]
  (let [n (:name callable)]
    (and (returns-bool? callable)
         (not (has-out-params? callable))
         (or (str/starts-with? n "is_")
             (str/starts-with? n "has_")
             (str/starts-with? n "can_")
             (and (str/starts-with? n "get_") (empty? (visible-params callable)))))))

(defn- getter?
  "get_x with no arguments that hands back a value."
  [callable]
  (and (str/starts-with? (:name callable) "get_")
       (empty? (visible-params callable))
       (not (returns-none? callable))
       (not (returns-bool? callable))))

(defn- predicate-stem
  "Name before the `?`: drops get_, keeps is_/has_/can_ (is-visible?,
  has-frame?, can-focus?). Keeping is_ means get_visible (visible?) and
  is_visible (is-visible?) don't collide, and is_ often means something
  different from the property getter (is_visible also checks the parents)."
  [n]
  (if (str/starts-with? n "get_") (subs n 4) n))

(defn base-name
  "Clojure name for a callable, ignoring collisions. `callable` is a map as
  produced by giran.gir (needs :kind, :name, :params, :return)."
  [callable]
  (let [n (:name callable)]
    (if (= :constructor (:kind callable))
      (snake->kebab n)
      (cond
        (predicate? callable) (str (snake->kebab (predicate-stem n)) "?")
        (getter? callable)    (snake->kebab (subs n 4))
        (command? callable)   (str (snake->kebab n) "!")
        :else                 (snake->kebab n)))))

(defn plain-name
  "Fallback used when `base-name` collides: the C name in kebab-case, keeping
  `!` on commands so side effects stay visible, and `get-`/`is-` so the
  clashing pair stays distinguishable."
  [callable]
  (if (= :constructor (:kind callable))
    (base-name callable)
    (str (snake->kebab (:name callable))
         (when (command? callable) "!"))))

(defn- api-name
  "The callable as other bindings name it: one that shadows another
  (g_timeout_add_full shadows timeout_add, g_list_model_get_object
  get_item) takes that one's name, which GIR then marks shadowed-by and
  giran.gir/usable? drops."
  [callable]
  (if-let [n (:shadows callable)] (assoc callable :name n) callable))

(defn assign-names
  "Given the callables of one type, returns a map of c-name -> clojure name.
  If two callables want the same name (e.g. get_foo and foo both want `foo`),
  every callable in that clash falls back to its plain name."
  [callables]
  (let [wanted  (map (fn [c] [c (base-name (api-name c))]) callables)
        by-name (group-by second wanted)
        clashes (set (for [[nm entries] by-name
                           :when (> (count entries) 1)]
                       nm))]
    (into {}
          (map (fn [[c nm]]
                 [(:c-name c) (if (clashes nm) (plain-name (api-name c)) nm)]))
          wanted)))

;; ---------------------------------------------------------------------------
;; Clashes with clojure.core

(def ^:private core-names
  (delay (into #{} (map name) (keys (ns-publics 'clojure.core)))))

(defn core-clash?
  "True if defining `clj-name` in a generated namespace would shadow a
  clojure.core var (name, type, get, first, ...). The generator should
  :exclude these in the generated ns form."
  [clj-name]
  (contains? @core-names clj-name))
