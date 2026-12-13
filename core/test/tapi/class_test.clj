(ns tapi.class-test
  (:require [clojure.test :refer [deftest is testing]]
            [tapi.class :as class]
            [tapi.property :as prop]
            [gobject.object :as gobject]))

(class/defclass Item
  {:properties {:text  :string
                :done  :boolean
                :n     {:type :int :min 0 :max 10 :default 3}
                :ratio :double
                :big   :int64}})

(defn- err [f] (try (f) nil (catch Exception e e)))

(deftest registration
  (is (= "TapiClassTestItem" (:type-name Item)) "named after the namespace and the var")
  (is (pos? (class/gtype Item)))
  (testing "registering again with the same properties answers the same class (reloading)"
    (is (= (class/gtype Item)
           (class/gtype (class/register! "TapiClassTestItem"
                                         {:properties {:text :string :done :boolean
                                                       :n {:type :int :min 0 :max 10 :default 3}
                                                       :ratio :double :big :int64}})))))
  (testing "with other properties it is refused: GLib cannot change a type"
    (is (re-find #"registered already with another parent, other properties, signals or interfaces"
                 (ex-message (err #(class/register! "TapiClassTestItem" {:properties {:text :string}}))))))
  (testing "property names are GObject's"
    (is (= "defclass TapiClassTestBad: property :done? is not a GObject property name (lowercase letters, digits and -, starting with a letter; :done would do)"
           (ex-message (err #(class/register! "TapiClassTestBad" {:properties {:done? :boolean}}))))))
  (testing "types and options are checked"
    (is (re-find #"has type :text, expected one of"
                 (ex-message (err #(class/register! "TapiClassTestBad2" {:properties {:a :text}})))))
    (is (re-find #"unknown options :layout"
                 (ex-message (err #(class/register! "TapiClassTestBad3" {:layout 1})))))
    (is (re-find #":signals must be a map of name -> spec"
                 (ex-message (err #(class/register! "TapiClassTestBad4" {:signals 1})))))))

(deftest state-and-properties
  (let [t (class/new Item {:text "a"})]
    (testing "defaults, then the init map"
      (is (= {:text "a" :done false :n 3 :ratio 0.0 :big 0} @(class/state t))))
    (testing "GObject reads and writes the atom"
      (is (= "a" (prop/get t :text)))
      (prop/set! t :n 7 :big 9000000000)
      (is (= [7 9000000000] ((juxt :n :big) @(class/state t))))
      (swap! (class/state t) assoc :ratio 0.5)
      (is (= 0.5 (prop/get t :ratio))))
    (testing "the atom may hold more than the properties"
      (swap! (class/state t) assoc :note {:any "data"})
      (is (= {:any "data"} (:note @(class/state t)))))
    (testing "one notify per changed property, none for a swap! that changes nothing"
      (let [seen (atom [])]
        (gobject/connect-notify! t (fn [_ p] (swap! seen conj p)))
        (swap! (class/state t) assoc :done true :text "b")
        (swap! (class/state t) assoc :done true)
        (prop/set! t :n 8)
        (is (= #{:done :text} (set (take 2 @seen))))
        (is (= [:n] (drop 2 @seen)))))
    (testing "values are checked at the swap!"
      (is (= "Cannot set TapiClassTestItem:done: expected true or false, got \"yes\""
             (ex-message (err #(swap! (class/state t) assoc :done "yes")))))
      (is (= "Cannot set TapiClassTestItem:n: expected an integer from 0 to 10, got 11"
             (ex-message (err #(swap! (class/state t) assoc :n 11)))))
      (is (= 8 (:n @(class/state t))) "a refused swap! changes nothing"))
    (testing "new takes properties only"
      (is (= "TapiClassTestItem has no property :txt; did you mean :text?"
             (ex-message (err #(class/new Item {:txt "x"}))))))
    (is (class/instance? Item t))
    (is (not (class/instance? Item 5)))))
