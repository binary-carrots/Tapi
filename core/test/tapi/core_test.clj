(ns tapi.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [tapi.core :as tapi]))

(def orientation (tapi/enum-table "GtkOrientation" [[:horizontal 0] [:vertical 1]]))
(def response (tapi/enum-table "GtkResponseType" [[:none -1] [:reject -2] [:nope -1]]))
(def binding-flags (tapi/flags-table "GBindingFlags"
                                   [[:default 0] [:bidirectional 1] [:sync-create 2]
                                    [:invert-boolean 4] [:both 3]]))

(deftest names
  (is (= "default-width" (tapi/->name :default-width)))
  (is (= "label" (tapi/->name "label")))
  (is (nil? (tapi/->name nil)))
  (is (thrown? Exception (tapi/->name 3))))

(deftest enums
  (is (= 1 (tapi/->enum orientation :vertical)))
  (is (= 7 (tapi/->enum orientation 7)) "integers pass through")
  (is (= :vertical (tapi/enum-> orientation 1)))
  (is (= 9 (tapi/enum-> orientation 9)) "unknown values come back as integers")
  (testing "negative values, and the first of two members with one value names it"
    (is (= -1 (tapi/->enum response :nope)))
    (is (= :none (tapi/enum-> response -1))))
  (testing "an unknown keyword says what was expected"
    (let [e (try (tapi/->enum orientation :diagonal) nil (catch Exception e e))]
      (is (= {:type :tapi/unknown-enum :enum "GtkOrientation" :value :diagonal
              :expected [:horizontal :vertical]}
             (ex-data e)))
      (is (re-find #":horizontal :vertical" (ex-message e)))
      (is (not (re-find #"did you mean" (ex-message e))) "nothing close, no guess")))
  (testing "a near miss suggests the member"
    (let [e (try (tapi/->enum orientation :vertcal) nil (catch Exception e e))]
      (is (= :vertical (:did-you-mean (ex-data e))))
      (is (re-find #"did you mean :vertical\? Expected one of" (ex-message e)))))
  (testing "flags suggest too"
    (is (= :sync-create
           (:did-you-mean (ex-data (try (tapi/->flags binding-flags #{:sync-crate}) nil
                                        (catch Exception e e))))))))

(deftest flags
  (is (= 2 (tapi/->flags binding-flags #{:sync-create})))
  (is (= 3 (tapi/->flags binding-flags [:bidirectional :sync-create])))
  (is (= 2 (tapi/->flags binding-flags :sync-create)))
  (is (= 0 (tapi/->flags binding-flags #{})))
  (is (= 0 (tapi/->flags binding-flags nil)))
  (is (= 0 (tapi/->flags binding-flags :default)))
  (is (= 3 (tapi/->flags binding-flags :both)) "masks are accepted going in")
  (is (= 6 (tapi/->flags binding-flags #{:sync-create 4})))
  (is (= #{} (tapi/flags-> binding-flags 0)))
  (is (= #{:bidirectional :sync-create} (tapi/flags-> binding-flags 3)) "masks never come out")
  (is (= #{:sync-create 64} (tapi/flags-> binding-flags 66)) "unnamed bits stay, as one integer")
  (is (= 66 (tapi/->flags binding-flags (tapi/flags-> binding-flags 66))) "and round-trip"))

(defn- bad-arg [& args]
  (try (apply tapi/bad-argument! args) nil (catch Exception e [(ex-message e) (ex-data e)])))

(deftest argument-errors
  (testing "a value of the wrong kind says what it got, and no range"
    (is (= ["gtk.box/new: spacing must be an integer (gint), got the string \"6\""
            {:type :tapi/bad-argument :function 'gtk.box/new :param :spacing
             :expected "an integer (gint)" :value "6"}]
           (bad-arg "gtk.box/new" "spacing" :integer "gint" "6" -2147483648 2147483647))))
  (testing "an integer out of range names the bound it broke, with :min and :max"
    (is (= ["f: n must be at most 255 (guint8), got 256" {:min 0 :max 255}]
           (update (bad-arg "f" "n" :integer "guint8" 256 0 255) 1 select-keys [:min :max])))
    (is (= "f: n must be at least 0 (guint), got -1"
           (first (bad-arg "f" "n" :integer "guint" -1 0 4294967295)))))
  (testing "the other checks"
    (is (= "f: x must be a number (gdouble), got the keyword :a" (first (bad-arg "f" "x" :number "gdouble" :a))))
    (is (= "f: c must be a character (gchar), got 97" (first (bad-arg "f" "c" :char "gchar" 97))))
    (is (= "f: s must be a string, got nil" (first (bad-arg "f" "s" :string "utf8" nil))))
    (is (= "f: s must be a string or nil, got a collection, [1]" (first (bad-arg "f" "s" :string-or-nil "utf8" [1]))))
    (is (= "f: self must be a GtkWidget, got nil" (first (bad-arg "f" "self" :not-nil "GtkWidget" nil))))
    (is (= "f: argv must be a collection of strings, got the string \"-v\""
           (first (bad-arg "f" "argv" :strings "utf8[]" "-v"))))
    (is (= "f: argv must be a collection of strings or nil, got 5"
           (first (bad-arg "f" "argv" :strings-or-nil "utf8[]" 5))))))

(deftest string-arrays
  (testing "what counts as a string array"
    (is (tapi/strings? ["a" "b"]))
    (is (tapi/strings? '("a")))
    (is (tapi/strings? []))
    (is (not (tapi/strings? "ab")))
    (is (not (tapi/strings? ["a" 1])))
    (is (not (tapi/strings? {"a" "b"})))
    (is (not (tapi/strings? nil))))
  (testing "a collection round-trips through a NULL-terminated char**"
    (is (= ["hello" "-v" "über"] (tapi/call-with-strv ["hello" "-v" "über"] tapi/read-strv)))
    (is (= [] (tapi/call-with-strv [] tapi/read-strv))))
  (testing "an array with a length reads that many strings"
    (is (= ["a" "b"] (tapi/call-with-strv ["a" "b" "c"] #(tapi/take-string-array % 2 :none))))
    (is (= [] (tapi/call-with-strv [] #(tapi/take-string-array % 0 :none))))
    (is (nil? (tapi/take-string-array 0 3 :full))))
  (testing "nil is passed as NULL and NULL reads back as nil"
    (is (= 0 (tapi/call-with-strv nil identity)))
    (is (nil? (tapi/read-strv 0)))
    (is (nil? (tapi/take-strv 0)))))

(deftest deprecated-warns-once
  (let [seen (atom [])
        old  @tapi/on-deprecated]
    (reset! tapi/on-deprecated #(swap! seen conj %))
    (try
      (dotimes [_ 3] (tapi/deprecated! "demo/old! is deprecated"))
      (tapi/deprecated! "demo/older! is deprecated")
      (is (= ["demo/old! is deprecated" "demo/older! is deprecated"] @seen))
      (finally (reset! tapi/on-deprecated old)))))
