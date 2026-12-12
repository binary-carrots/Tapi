(ns tapi.action
  "Actions declared as data, on an application, a window or any widget:

      (action/install! app
        {:add-item {:accels [\"<Control>n\"] :on-activate #(add-todo!)}
         :zoom     {:parameter :int :on-activate (fn [pct] (zoom! pct))}
         :dark     {:state dark? :on-change (fn [on?] (restyle! on?))}
         :quit     #(gio-app/quit! app)})                ; a function alone: :on-activate

      (action/set-action! btn app :add-item)            ; the button activates it
      (action/set-action! zoom-btn app :zoom 150)       ; with this parameter
      (action/set-enabled! app :add-item false)         ; insensitive everywhere

  `install!` adds one GSimpleAction per entry and answers its target. The
  target says the prefix that buttons and menus use:

      a GApplication              app.
      a GtkApplicationWindow      win.   (an Adw.ApplicationWindow is one)
      any widget, with a prefix   (install! widget :todo {...}): a group of
                                  its own, which the widget and everything
                                  inside it can activate as todo.<name>
      any other GActionMap        no prefix of its own: the one it is
                                  inserted under (see below)

  An entry is a function (what activation runs) or a map:

      :on-activate  run on activation: (f) for an action with no parameter,
                    (f value) with its Clojure value for one with a parameter
      :parameter    the parameter's type: :boolean :string :int :uint :int64
                    :uint64 :double, or any GVariant type string (\"(si)\")
      :state        makes the action stateful: its first state, a value or
                    an atom. An atom and the action stay in step both ways:
                    swap!ing it sets the action's state, and a change GTK
                    asks for (a toggle, a radio choice) is reset! into it,
                    so the atom's validator can refuse one.
      :state-type   the state's type, as :parameter; by default the
                    parameter's type, else inferred from the first state
      :on-change    (f value) after the state changes, from either side
      :enabled      false makes the action insensitive (default true)
      :accels       shortcuts, [\"<Control>n\"], for an application or a
                    window that belongs to one; actions without a parameter

  An object that is not a widget can own actions too, through a group of
  its own (a GSimpleActionGroup, which is a GActionMap). Its actions reach
  buttons once the group is inserted into a widget under a prefix:

      (def group (action/install! (simple-action-group/new)
                   {:save #(save! doc) :close #(close! doc)}))
      (widget/insert-action-group! win \"doc\" group)  ; doc.save, doc.close
      (action/set-action! btn group :doc :save)

  An installed action is named again by its target and name, and a
  widget's or a group's by it, its prefix and the name: `(set-action! btn
  row :todo :delete)`. A group does not know the prefix it was inserted
  under, so the prefix given is not checked against it. `set-action!`, `set-enabled!` and `qualify` (the name as
  a string, \"app.add-item\", for a menu) all throw for an action that is
  not there, so a name cannot drift from its action.

  A widget class can have actions of its own, which every instance has,
  with nothing made per instance (gtk_widget_class_install_action). Give
  them in `defclass`:

      (class/defclass TodoRow
        {:parent     (box/gtype)
         :properties {:done :boolean}
         :actions    {:todo {:delete #(remove-row! %)       ; (f row)
                             :done   {:property :done}}}})  ; toggles :done

      (set-enabled! row :todo :delete false)                ; this row's only

  or call `install-class!` from `:class-init`. Their handlers get the
  widget first; their state is a property, not an atom.

  Stateful actions keep GLib's defaults when they have no :on-activate:
  activating a boolean one toggles it, and one whose parameter type is its
  state type (a radio choice) takes the parameter as its new state.

  Handlers that throw are reported like any signal handler's (tapi.signal);
  GTK never sees the exception.

  Needs libgio-2.0 and libgtk-4 declared under :jolt/native in deps.edn."
  (:require [clojure.string :as str]
            [jolt.ffi :as ffi]
            [tapi.abi :as abi]
            [tapi.callback :as callback]
            [tapi.core :as tapi]
            [tapi.object :as obj]
            [tapi.ownership :as own]
            [tapi.signal :as signal]
            [tapi.variant :as variant]))

;; ---------------------------------------------------------------------------
;; C functions

(ffi/defcfn ^:private simple-action-new "g_simple_action_new" [:string :pointer] :pointer)
(ffi/defcfn ^:private simple-action-new-stateful "g_simple_action_new_stateful"
  [:string :pointer :pointer] :pointer)
(ffi/defcfn ^:private simple-action-set-state "g_simple_action_set_state" [:pointer :pointer] :void)
(ffi/defcfn ^:private simple-action-set-enabled "g_simple_action_set_enabled" [:pointer :int] :void)
(ffi/defcfn ^:private simple-action-group-new "g_simple_action_group_new" [] :pointer)
(ffi/defcfn ^:private action-get-state "g_action_get_state" [:pointer] :pointer)
(ffi/defcfn ^:private action-name-is-valid "g_action_name_is_valid" [:string] :int)
(ffi/defcfn ^:private action-map-add "g_action_map_add_action" [:pointer :pointer] :void)
(ffi/defcfn ^:private action-map-lookup "g_action_map_lookup_action" [:pointer :string] :pointer)
(ffi/defcfn ^:private widget-insert-action-group "gtk_widget_insert_action_group"
  [:pointer :string :pointer] :void)
(ffi/defcfn ^:private window-get-application "gtk_window_get_application" [:pointer] :pointer)
(ffi/defcfn ^:private set-accels-for-action "gtk_application_set_accels_for_action"
  [:pointer :string :pointer] :void)
(ffi/defcfn ^:private variant-type-new "g_variant_type_new" [:string] :pointer)
(ffi/defcfn ^:private variant-type-free "g_variant_type_free" [:pointer] :void)
(ffi/defcfn ^:private variant-type-dup-string "g_variant_type_dup_string" [:pointer] :pointer)
(ffi/defcfn ^:private action-get-parameter-type "g_action_get_parameter_type" [:pointer] :pointer)
(ffi/defcfn ^:private actionable-set-action-name "gtk_actionable_set_action_name" [:pointer :pointer] :void)
(ffi/defcfn ^:private actionable-set-target-value "gtk_actionable_set_action_target_value"
  [:pointer :pointer] :void)

(ffi/defcfn ^:private class-install-action "gtk_widget_class_install_action"
  [:pointer :pointer :pointer :pointer] :void)
(ffi/defcfn ^:private class-install-property-action "gtk_widget_class_install_property_action"
  [:pointer :pointer :pointer] :void)
(ffi/defcfn ^:private class-query-action "gtk_widget_class_query_action"
  [:pointer :uint :pointer :pointer :pointer :pointer] :int)
(ffi/defcfn ^:private widget-action-set-enabled "gtk_widget_action_set_enabled"
  [:pointer :pointer :int] :void)
(ffi/defcfn ^:private widget-get-type "gtk_widget_get_type" [] :size_t)
(ffi/defcfn ^:private type-is-a "g_type_is_a" [:size_t :size_t] :int)
(ffi/defcfn ^:private type-parent "g_type_parent" [:size_t] :size_t)
(ffi/defcfn ^:private type-name-of "g_type_name" [:size_t] :string)
(ffi/defcfn ^:private find-property "g_object_class_find_property" [:pointer :string] :pointer)

(def ^:private tc-action-map (obj/type-check :GActionMap "Gio.ActionMap"))
(def ^:private tc-application (obj/type-check :GApplication "Gio.Application"))
(def ^:private tc-gtk-application (obj/type-check :GtkApplication "Gtk.Application"))
(def ^:private tc-app-window (obj/type-check :GtkApplicationWindow "Gtk.ApplicationWindow"))
(def ^:private tc-window (obj/type-check :GtkWindow "Gtk.Window"))
(def ^:private tc-widget (obj/type-check :GtkWidget "Gtk.Widget"))
(def ^:private tc-actionable (obj/type-check :GtkActionable "Gtk.Actionable"))
(def ^:private tc-simple-action (obj/type-check :GSimpleAction "Gio.SimpleAction"))

(def ^:private activate-sig
  (signal/sig {:args [{:ffi :pointer :marshal :variant}] :ret {:ffi :void :marshal :none}}))
(def ^:private notify-sig
  (signal/sig {:args [{:ffi :pointer :marshal :param-name}] :ret {:ffi :void :marshal :none}}))

;; ---------------------------------------------------------------------------
;; Errors

(defn- bad! [msg data]
  (throw (ex-info msg (merge {:type :tapi/bad-action} data))))

(def ^:private spec-keys
  #{:on-activate :parameter :state :state-type :on-change :enabled :accels})

(defn- check-spec! [nm spec]
  (when-not (or (fn? spec) (map? spec))
    (bad! (str "action " nm ": expected a function or a map, got " (pr-str spec))
          {:action nm :value spec}))
  (when (map? spec)
    (doseq [k (keys spec) :when (not (spec-keys k))]
      (let [guess (tapi/did-you-mean (sort spec-keys) (name k))]
        (bad! (str "action " nm ": unknown key " k
                   (when guess (str "; did you mean " guess "?")))
              (cond-> {:action nm :key k} guess (assoc :did-you-mean guess)))))
    (doseq [k [:on-activate :on-change]
            :let [f (get spec k)] :when (and (some? f) (not (fn? f)))]
      (bad! (str "action " nm ": " k " must be a function, got " (pr-str f))
            {:action nm :key k :value f}))))

;; ---------------------------------------------------------------------------
;; Types and names

(def ^:private type-keywords
  {:boolean "b" :string "s" :int "i" :uint "u" :int64 "x" :uint64 "t" :double "d"})

(defn- type-string
  "A GVariant type string from a keyword in `type-keywords` or a string."
  [nm k t]
  (cond
    (nil? t)    nil
    (string? t) (try (variant/check-type! t)
                     (catch clojure.lang.ExceptionInfo e
                       (bad! (str "action " nm ": " k " " (ex-message e))
                             {:action nm :key k :value t})))
    :else (or (type-keywords t)
              (bad! (str "action " nm ": " k " must be a GVariant type string or one of "
                         (str/join " " (sort (keys type-keywords))) ", got " (pr-str t))
                    {:action nm :key k :value t}))))

(defn- action-name
  "The name string of keyword or string `k`. GIO allows dots in a name, but
  they would read as a prefix (app.x.y), so they are refused here."
  [k]
  (let [n (if (keyword? k) (subs (str k) 1) k)]
    (when-not (and (string? n) (not (str/includes? n "."))
                   (tapi/gboolean->bool (action-name-is-valid n)))
      (bad! (str "Not an action name: " (pr-str k)
                 " (letters, digits and '-'; no prefix like \"app.\")")
            {:action k}))
    n))

(defn- prefix-of
  "The prefix buttons use for the actions of action map `target`, or nil."
  [target]
  (cond
    (obj/checked-ptr target tc-application) "app"
    (obj/checked-ptr target tc-app-window)  "win"))

(defn- application-of
  "The GtkApplication whose accels reach `target`'s actions, or nil."
  [target]
  (or (when (obj/checked-ptr target tc-gtk-application) target)
      (when-let [w (obj/checked-ptr target tc-window)]
        (tapi/ptr->obj (window-get-application w)))))

;; ---------------------------------------------------------------------------
;; One action

(defn- with-variant-type [t f]
  (if (nil? t)
    (f 0)
    (let [vt (variant-type-new t)]
      (try (f vt) (finally (variant-type-free vt))))))

(defn- new-action
  "A handle for a new GSimpleAction named `n`."
  [n param-type state-type first-state]
  (own/adopt
   (with-variant-type param-type
     (fn [pt]
       (if (some? state-type)
         ;; the constructor sinks the floating state
         (simple-action-new-stateful n pt (variant/floating state-type first-state))
         (simple-action-new n pt))))))

(defn- sync-atom!
  "Keeps atom `a` and the state of `action` in step. GTK's requests are
  reset! into the atom; the atom's changes become the action's state. The
  watch holds the action weakly, and goes when the action has."
  [action a state-type]
  (let [ref (java.lang.ref.WeakReference. action)
        key [::state (obj/id action)]]
    (add-watch a key
               (fn [k a _ new]
                 (if-let [act (.get ref)]
                   (variant/call-with (variant/new state-type new)
                                      #(simple-action-set-state (obj/ptr act) %))
                   (remove-watch a k))))
    ;; GTK asks (a toggle, a radio choice): the atom decides, through its
    ;; validator; a refusal leaves both as they were
    (signal/connect! action "change-state" activate-sig
                     (fn [_ v]
                       (let [x  @v
                             ok (get-validator a)]
                         (when (or (nil? ok) (ok x))
                           (reset! a x)))))))

(defn- make-action
  "A GSimpleAction for entry `nm` -> `spec`, connected as the spec says."
  [nm spec]
  (check-spec! nm spec)
  (let [spec       (if (fn? spec) {:on-activate spec} spec)
        {:keys [on-activate on-change state enabled]} spec
        n          (action-name nm)
        param-type (type-string nm :parameter (:parameter spec))
        atom?      (instance? clojure.lang.IAtom state)
        first-st   (if atom? @state state)
        stateful?  (contains? spec :state)
        state-type (when stateful?
                     (or (type-string nm :state-type (:state-type spec)) param-type))
        ;; a state that does not fit its type, or has none to infer, is a
        ;; mistake in the spec: say which action
        action     (try (let [st (when stateful?
                                   (or state-type (variant/type-string (variant/new first-st))))]
                          (new-action n param-type st first-st))
                        (catch clojure.lang.ExceptionInfo e
                          (bad! (str "action " nm ": " (ex-message e))
                                (merge (ex-data e) {:type :tapi/bad-action :action nm}))))
        state-type (when stateful? (variant/type-string (variant/take (action-get-state (obj/ptr action)))))]
    (when (some? on-activate)
      (signal/connect! action "activate" activate-sig
                       (if param-type
                         (fn [_ v] (on-activate (variant/value v)))
                         (fn [_ _] (on-activate)))))
    (when atom? (sync-atom! action state state-type))
    (when (some? on-change)
      (signal/connect! action "notify::state" notify-sig
                       (fn [self _]
                         (on-change (variant/value (variant/take (action-get-state (obj/ptr self))))))))
    (when (false? enabled) (simple-action-set-enabled (obj/ptr action) 0))
    action))

;; ---------------------------------------------------------------------------
;; Widget groups. GTK keeps a widget's groups but cannot answer them, so
;; they are kept here too, by widget pointer, until the widget is finalized.
;; Not until it is destroyed, nor until its handle goes: a handle can be
;; collected while C keeps the widget, and a pointer is reused once the
;; widget is freed, so an entry that outlived its widget would give a new
;; one its actions.

;; The table keeps pointers: the group's handle is rooted in the widget's
;; (own/hold-by!), so a handler that captures the widget does not keep it.
(defonce ^:private groups (atom {}))   ; widget pointer -> {prefix group pointer}

(ffi/defcfn ^:private weak-ref "g_object_weak_ref" [:pointer :pointer :pointer] :void)

(defonce ^:private forget-groups
  (ffi/foreign-callable
   (fn [w _] (swap! groups dissoc w) nil)
   [:pointer :pointer] :void :collect-safe))

(defn- group-of!
  "The group of widget pointer `w` under `prefix`, a pointer, made and
  inserted the first time."
  [w prefix]
  (or (get-in @groups [w prefix])
      (let [group (own/adopt (simple-action-group-new))
            gp    (obj/ptr group)]
        (when-not (contains? @groups w)
          (weak-ref w forget-groups w))
        (swap! groups assoc-in [w prefix] gp)
        ;; the widget keeps the group in C; then, not before, root the
        ;; handle in the widget's: until here the use of `group` keeps it
        ;; reachable, and from the insert on, C's reference does
        (widget-insert-action-group w prefix gp)
        (own/hold-by! group (own/acquire w))
        gp)))

;; ---------------------------------------------------------------------------
;; Class actions: gtk_widget_class_install_action. GTK's activate function
;; has no user_data, so one C function serves every class action: it finds
;; the handler by the widget's type (or the nearest ancestor that installed
;; the action) and the action's full name.

(defonce ^:private class-actions (atom {}))   ; GType -> {"prefix.name" {:param "s"|nil ...}}

(defn- class-action
  "The class action `full-name` (\"todo.delete\") that instances of GType
  `g` have, from `g` or an ancestor; nil if none."
  [g full-name]
  (loop [g g]
    (when-not (zero? g)
      (or (get-in @class-actions [g full-name]) (recur (type-parent g))))))

(defn- report! [what e]
  (try (@callback/on-error what e) (catch Exception _ nil)))

(defonce ^:private class-activate
  (ffi/foreign-callable
   (fn [w nm param]
     (let [full (ffi/ptr->string nm)]
       (try
         (let [{:keys [on-activate]} (class-action (obj/instance-gtype w) full)
               widget (own/acquire w)]
           (when on-activate
             (if (ffi/null? param)
               (on-activate widget)
               (on-activate widget (variant/->clj param)))))
         (catch Exception e (report! (str "class action " full) e))))
     nil)
   [:pointer :pointer :pointer] :void :collect-safe))

(def ^:private class-spec-keys #{:on-activate :parameter :property})

(defn- check-class-spec! [nm spec]
  (when-not (or (fn? spec) (map? spec))
    (bad! (str "class action " nm ": expected a function or a map, got " (pr-str spec))
          {:action nm :value spec}))
  (when (map? spec)
    (doseq [k (keys spec) :when (not (class-spec-keys k))]
      (bad! (str "class action " nm ": " k
                 (case k
                   (:state :state-type :on-change)
                   " is not for class actions; their state is a property: {:property :name}"
                   :enabled " is not for class actions; each widget enables them (set-enabled!)"
                   :accels  " is not for class actions"
                   (let [guess (tapi/did-you-mean (sort class-spec-keys) (name k))]
                     (str " is not a key" (when guess (str "; did you mean " guess "?"))))))
            {:action nm :key k}))
    (let [{:keys [on-activate property]} spec]
      (cond
        (and (contains? spec :property) (or (contains? spec :on-activate) (contains? spec :parameter)))
        (bad! (str "class action " nm ": :property is an action of its own;"
                   " it takes no :on-activate or :parameter")
              {:action nm})
        (and (nil? on-activate) (nil? property))
        (bad! (str "class action " nm ": needs :on-activate or :property") {:action nm})
        (and (some? on-activate) (not (fn? on-activate)))
        (bad! (str "class action " nm ": :on-activate must be a function, got " (pr-str on-activate))
              {:action nm :key :on-activate :value on-activate})))))

(defn- query-param
  "The parameter type string GTK gives class action `full-name` of class
  structure `klass` (nil for none), or ::none when it has no such action."
  [klass full-name]
  (let [owner (ffi/alloc :size_t) nm (ffi/alloc :pointer)
        pt    (ffi/alloc :pointer) prop (ffi/alloc :pointer)]
    (try
      (loop [i 0]
        (if (zero? (class-query-action klass i owner nm pt prop))
          ::none
          (if (= full-name (ffi/ptr->string (ffi/read nm :pointer)))
            (let [t (ffi/read pt :pointer)]
              (when-not (ffi/null? t) (tapi/take-string (variant-type-dup-string t))))
            (recur (inc i)))))
      (finally (run! ffi/free [owner nm pt prop])))))

(defn install-class!
  "Installs actions on a widget class, as C does in class_init with
  gtk_widget_class_install_action, and answers nil. Call it from
  `:class-init` (tapi.class/defclass), with the class it is given:

      (class/defclass TodoRow
        {:parent     (box/gtype)
         :properties {:done :boolean}
         :class-init (fn [klass]
                       (action/install-class! klass :todo
                         {:delete #(remove-row! %)                ; (f widget)
                          :rename {:parameter :string
                                   :on-activate (fn [row s] ...)} ; (f widget value)
                          :done   {:property :done}}))})          ; toggles :done

  Every instance has the actions, as `prefix.name` (todo.delete), for the
  widget and everything inside it; nothing is made per instance. An entry
  is a function or a map:

      :on-activate  run with the widget that has the action, and the
                    parameter's Clojure value when there is one
      :parameter    the parameter's type, as for install!
      :property     a property of the class (its own or inherited): the
                    action sets it (gtk_widget_class_install_property_action).
                    A boolean one toggles, others take a value of its type.
                    Its state is the property, so no :on-activate.

  A widget enables or disables them one by one: (set-enabled! row :todo
  :delete false). Subclasses inherit them."
  [klass prefix actions]
  (let [g (when (and (integer? klass) (>= klass 65536)) (ffi/read klass :size_t abi/class-type))]
    (when-not (and g (not (zero? (type-is-a g (widget-get-type)))))
      (bad! (str "install-class! needs a widget class (the klass :class-init is given), got "
                 (if g (str "the class of " (type-name-of g)) (pr-str klass)))
            {:value klass}))
    (when-not (map? actions)
      (bad! (str "install-class!: actions must be a map of name -> spec, got " (pr-str actions))
            {:value actions}))
    (let [pre (action-name prefix)
          ;; everything is checked before anything is installed
          entries
          (doall
           (for [[nm spec] actions]
             (do (check-class-spec! nm spec)
                 (let [spec (if (fn? spec) {:on-activate spec} spec)
                       full (str pre "." (action-name nm))
                       pt   (type-string nm :parameter (:parameter spec))
                       prop (some-> (:property spec) tapi/->name)]
                   (when (get-in @class-actions [g full])
                     (bad! (str (type-name-of g) " has a class action " full " already")
                           {:action nm}))
                   (when (and prop (ffi/null? (find-property klass prop)))
                     (bad! (str "class action " nm ": " (type-name-of g) " has no property :" prop)
                           {:action nm :property (keyword prop)}))
                   [full spec pt prop]))))]
      (doseq [[full spec pt prop] entries]
        (tapi/call-with-cstring
         full
         (fn [n]
           (if prop
             (tapi/call-with-cstring prop #(class-install-property-action klass n %))
             (if pt
               (tapi/call-with-cstring pt #(class-install-action klass n % class-activate))
               (class-install-action klass n 0 class-activate)))))
        (let [param (query-param klass full)]
          (when (= ::none param)
            (bad! (str "GTK refused class action " full
                       (when prop (str " for property :" prop
                                       " (it must be readable, writable, not construct-only,"
                                       " and a boolean, number, string or enum)")))
                  {:action full}))
          (swap! class-actions assoc-in [g full]
                 {:on-activate (:on-activate spec) :param param :property prop}))))
    nil))

;; ---------------------------------------------------------------------------
;; API: installing

(defn- install-into!
  "Adds the actions of `actions` to action map pointer `map-ptr`; `prefix`
  and `app` are for accels (nil when there are none to set)."
  [map-ptr actions prefix app]
  ;; everything is checked and made before anything is added
  (let [made  (doall (for [[nm spec] actions] [nm spec (make-action nm spec)]))
        map-h (own/acquire map-ptr)]
    (doseq [[nm spec action] made]
      (action-map-add map-ptr (obj/ptr action))
      ;; rooted in the map's handle, not globally, once the map holds it: a
      ;; handler that captures the map (or what owns it) does not keep it
      (own/hold-by! action map-h)
      (when-let [accels (when (map? spec) (:accels spec))]
        (tapi/call-with-strv accels
                           #(set-accels-for-action (obj/ptr app) (str prefix "." (action-name nm)) %))))))

(defn- check-accels!
  "Accels need an application to hold them and a prefix to name the action
  by; an action with a parameter would need a target per shortcut."
  [actions prefix app what]
  (doseq [[nm spec] actions
          :let [accels (when (map? spec) (:accels spec))]
          :when (some? accels)]
    (cond
      (not (tapi/strings? accels))
      (bad! (str "action " nm ": :accels must be a collection of strings, got " (pr-str accels))
            {:action nm :key :accels :value accels})
      (some? (:parameter spec))
      (bad! (str "action " nm ": :accels for an action with a parameter is not supported;"
                 " give it a parameterless action")
            {:action nm :key :accels})
      (or (nil? app) (nil? prefix))
      (bad! (str "action " nm ": :accels need " what)
            {:action nm :key :accels}))))

(defn install!
  "Adds the actions `actions` (a map of name -> function or spec, see the
  namespace doc) to `target`, and answers `target`.

  With two arguments `target` is an action map: an application or an
  application window. With three it is any widget, and the actions form a
  group of their own under `prefix` (a keyword or string): installing again
  under the same prefix adds to that group."
  ([target actions]
   (let [p (obj/checked-ptr target tc-action-map)]
     (when-not p
       (bad! (str "install! needs an action map (an application, an application window or a group), got "
                  (or (obj/type-name target) (pr-str target))
                  (when (obj/checked-ptr target tc-widget)
                    "; for another widget, give a prefix: (install! widget :prefix actions)"))
             {:value target}))
     (when-not (map? actions)
       (bad! (str "install!: actions must be a map of name -> spec, got " (pr-str actions))
             {:value actions}))
     (let [prefix (prefix-of target)
           app    (application-of target)]
       (check-accels! actions prefix app
                      "an application, or a window that belongs to one (set its application first)")
       (install-into! p actions prefix app))
     target))
  ([widget prefix actions]
   (let [w (obj/checked-ptr widget tc-widget)
         n (action-name prefix)]
     (when-not w
       (bad! (str "install! with a prefix needs a widget, got "
                  (or (obj/type-name widget) (pr-str widget)))
             {:value widget}))
     (when-not (map? actions)
       (bad! (str "install!: actions must be a map of name -> spec, got " (pr-str actions))
             {:value actions}))
     (check-accels! actions nil nil
                    "an application: install the action on the application or its window instead")
     ;; GTK would let the group's action hide the class's without a word
     (doseq [[nm _] actions
             :let [full (str n "." (action-name nm))]
             :when (class-action (obj/instance-gtype w) full)]
       (bad! (str (obj/type-name widget) " has a class action " full " already")
             {:prefix prefix :action nm}))
     (install-into! (group-of! w n) actions nil nil)
     widget)))

;; ---------------------------------------------------------------------------
;; Finding an action again

(defn- param-type-of
  "The parameter type string of action pointer `a`, or nil for none."
  [a]
  (let [t (action-get-parameter-type a)]
    (when-not (ffi/null? t) (tapi/take-string (variant-type-dup-string t)))))

(declare found-in-group found-in-widget)

(defn- plain-map?
  "Whether `target` is an action map with no prefix of its own: a group
  (not an application, an application window or another widget)."
  [target]
  (and (obj/checked-ptr target tc-action-map)
       (not (obj/checked-ptr target tc-widget))
       (nil? (prefix-of target))))

(defn- found
  "{:name \"prefix.name\" :action ptr} for action `nm` of an application,
  an application window, a group named with `prefix`, or a widget's group
  under `prefix`; throws when there is no such action."
  ([target nm]
   (let [p (obj/checked-ptr target tc-action-map)
         n (action-name nm)]
     (cond
       (nil? p)
       (bad! (str "expected an application or an application window, got "
                  (or (obj/type-name target) (pr-str target))
                  (when (obj/checked-ptr target tc-widget)
                    "; for a widget's actions, give the prefix too"))
             {:value target})
       (nil? (prefix-of target))
       (bad! (str (obj/type-name target) " is neither an application nor an application window,"
                  " so its actions have no prefix: give the one it is inserted under,"
                  " (... group :doc " (pr-str nm) ")")
             {:action nm})
       :else
       (let [a (action-map-lookup p n)]
         (when (ffi/null? a)
           (bad! (str (obj/type-name target) " has no action " (pr-str nm)) {:action nm}))
         {:name (str (prefix-of target) "." n) :action a}))))
  ([widget prefix nm]
   (if (plain-map? widget)
     (found-in-group widget prefix nm)
     (found-in-widget widget prefix nm))))

(defn- found-in-group [group prefix nm]
  (let [n (action-name nm)
        a (action-map-lookup (obj/checked-ptr group tc-action-map) n)]
    (when (ffi/null? a)
      (bad! (str (obj/type-name group) " has no action " (pr-str nm)) {:action nm}))
    {:name (str (action-name prefix) "." n) :action a}))

(defn- found-in-widget [widget prefix nm]
  (let [w    (obj/checked-ptr widget tc-widget)
        pre  (action-name prefix)
        n    (action-name nm)
        full (str pre "." n)
        g    (when w (get-in @groups [w pre]))
        a    (when g (action-map-lookup g n))
        ca   (when w (class-action (obj/instance-gtype w) full))]
    (cond
      (nil? w) (bad! (str "expected a widget, got " (or (obj/type-name widget) (pr-str widget)))
                     {:value widget})
      (and a (not (ffi/null? a))) {:name full :action a}
      ca       {:name full :class ca :widget w}
      (nil? g) (bad! (str (obj/type-name widget) " has no actions installed under "
                          (pr-str prefix))
                     {:prefix prefix})
      :else    (bad! (str (obj/type-name widget) " has no action "
                          (pr-str prefix) " " (pr-str nm))
                     {:prefix prefix :action nm}))))

(defn- find-by
  "`found` for the arguments of qualify, set-action! and set-enabled!:
  [target name] or [widget prefix name], then at most `n-rest` more, which
  come back with it: [found more]."
  [target args n-rest]
  (let [widget? (or (and (obj/checked-ptr target tc-widget)
                         (not (obj/checked-ptr target tc-action-map)))
                    (plain-map? target))
        n-name  (if widget? 2 1)
        [names more] (split-at n-name args)]
    (when (or (< (count names) n-name) (> (count more) n-rest))
      (bad! (if widget?
              "a widget's or a group's action is named by it, its prefix and the name: (... row :todo :delete)"
              "an application's or a window's action is named by it and the name: (... app :quit)")
            {:value (vec args)}))
    [(apply found target names) more]))

;; ---------------------------------------------------------------------------
;; API: naming, connecting, enabling

(defn qualify
  "The full name of an action, as a button or a menu names it. Throws if
  there is no such action, so a name cannot drift from the action it
  means.

      (qualify app :add-item)        ; => \"app.add-item\"
      (qualify win :close)           ; => \"win.close\"
      (qualify row :todo :delete)    ; => \"todo.delete\", installed on row"
  [target & args]
  (:name (first (find-by target args 0))))

(defn set-action!
  "Connects `widget` (a button, a check button, a switch: any GtkActionable)
  to an action, and answers the widget:

      (set-action! btn app :add-item)
      (set-action! btn app :zoom 150)            ; the parameter it activates with
      (set-action! check app :theme \"dark\")    ; radio: active while the state is \"dark\"
      (set-action! btn row :todo :delete)        ; installed on row under :todo
      (set-action! btn nil)                      ; no action

  The action must exist, and a value is made with the action's parameter
  type (an int 150 for a :int parameter), so it needs no tapi.variant. An
  action with a parameter needs a value; one without takes none."
  [widget target & args]
  (let [w (obj/checked-ptr widget tc-actionable)]
    (when-not w
      (bad! (str "set-action! needs a widget that can have an action (GtkActionable), got "
                 (or (obj/type-name widget) (pr-str widget)))
            {:value widget}))
    (if (nil? target)
      ;; the name first: a target alone does no harm, a name without its target warns
      (do (actionable-set-action-name w 0)
          (actionable-set-target-value w 0))
      (let [[{:keys [name action class]} more] (find-by target args 1)
            pt     (if class (:param class) (param-type-of action))
            value? (seq more)
            value  (first more)]
        (cond
          (and pt (not value?))
          (bad! (str "action " name " takes a parameter of type " pt "; give a value")
                {:action name :parameter-type pt})
          (and value? (nil? pt))
          (bad! (str "action " name " takes no parameter, got " (pr-str value))
                {:action name :value value}))
        ;; the old name off, then the target, then the name: GTK warns about
        ;; any moment where the name and the target do not fit
        (actionable-set-action-name w 0)
        (if pt
          (variant/call-with (try (variant/new pt value)
                                  (catch clojure.lang.ExceptionInfo e
                                    (bad! (str "action " name ": " (ex-message e))
                                          (merge (ex-data e) {:type :tapi/bad-action :action name}))))
                             #(actionable-set-target-value w %))
          (actionable-set-target-value w 0))
        (tapi/call-with-cstring name #(actionable-set-action-name w %))))
    widget))

(defn set-enabled!
  "Enables or disables an action, and answers `target`. A disabled action's
  buttons and menu items are insensitive, and its shortcuts do nothing.

      (set-enabled! app :add-item false)
      (set-enabled! row :todo :delete true)   ; a group's, or a class action

  A class action (install-class!) is enabled per widget: the others of its
  class keep theirs."
  [target & args]
  (let [[{:keys [name action class widget]} more] (find-by target args 1)
        on? (first more)]
    (when-not (seq more)
      (bad! (str "set-enabled! " name ": give true or false") {:action name}))
    (if class
      ;; a class action: this widget's, alone
      (tapi/call-with-cstring name #(widget-action-set-enabled widget % (tapi/->gboolean on?)))
      (do (when-not (obj/checked-ptr action tc-simple-action)
            (bad! (str "action " name " was not made by tapi.action (not a GSimpleAction)")
                  {:action name}))
          (simple-action-set-enabled action (tapi/->gboolean on?))))
    target))
