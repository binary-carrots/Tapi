(ns tapi.boxed-test
  "Struct handles against real C: fields read and written through layouts,
  maps standing for structs, caller-allocated out parameters, bitfields
  read back by GLib's own getters, and structs passed and returned by value
  (through libc, since no function of the GTK stack takes one). Needs no
  display: GdkRGBA, GdkRectangle, GDate and graphene are plain C."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.boxed :as boxed]
            [gdk.rectangle :as rect]
            [gdk.rgba :as rgba]
            [glib.date :as date]
            [graphene.point :as point]
            [graphene.rect :as grect]))

(defn- err [f]
  (try (f) nil (catch Exception e e)))

(deftest fields-of-a-struct
  (let [c (rgba/from-map {:red 1 :green 0.5 :alpha 0.25})]
    (is (= [1.0 0.5 0.0 0.25] [(:red c) (:green c) (:blue c) (:alpha c)]))
    (is (= {:red 1.0 :green 0.5 :blue 0.0 :alpha 0.25} (boxed/fields c)))
    (is (= "GdkRGBA" (boxed/type-name c)))
    (is (= "rgba(255,128,0,0.25)" (rgba/to-string c)) "C reads what the map wrote")
    (testing "a copy C made reads its fields too"
      (is (= 0.25 (:alpha (rgba/copy c)))))
    (testing "get with a default answers it for a field the type lacks"
      (is (= :none (get c :purple :none))))))

(deftest maps-stand-for-structs
  (is (rgba/equal (rgba/from-map {:red 1 :alpha 1}) {:red 1 :alpha 1}))
  (is (not (rgba/equal {:red 1 :alpha 1} {:red 1})))
  (testing "as self, as an argument, and C fills a struct of ours in"
    (let [[hit? r] (rect/intersect {:x 0 :y 0 :width 10 :height 10}
                                   {:x 5 :y 5 :width 10 :height 10})]
      (is (true? hit?))
      (is (= {:x 5 :y 5 :width 5 :height 5} (boxed/fields r)))
      (is (= "GdkRectangle" (boxed/type-name r))))
    (is (false? (first (rect/intersect {:x 0 :y 0 :width 1 :height 1}
                                       {:x 5 :y 5 :width 1 :height 1}))))
    (is (= {:x 0 :y 0 :width 15 :height 15}
           (boxed/fields (rect/union {:x 0 :y 0 :width 10 :height 10}
                                     {:x 5 :y 5 :width 10 :height 10})))))
  (testing "C writes into a handle's own memory"
    (let [c (rgba/from-map {})]
      (is (true? (rgba/parse c "#ff8000")))
      (is (= [1.0 0.0] [(:red c) (:blue c)])))))

(deftest nested-structs
  (let [r (grect/from-map {:origin {:x 1 :y 2} :size {:width 10 :height 20}})]
    (is (= {:x 1.0 :y 2.0} (:origin r)))
    (is (= {:width 10.0 :height 20.0} (:size r)))
    (is (= {:x 6.0 :y 12.0} (boxed/fields (grect/get-center r))))
    (is (= 200.0 (grect/area {:origin {:x 0 :y 0} :size {:width 10 :height 20}})))
    (is (= {:x 3.0 :y 4.0} (boxed/fields (point/from-map {:x 3 :y 4}))))))

(deftest bitfields-agree-with-c
  (let [d (date/new-dmy 9 :december 2026)]
    (is (= [9 12 2026] [(:day d) (:month d) (:year d)]) "the handle reads C's bits")
    (is (= 1 (:dmy d)))
    (date/add-days! d 30)
    ;; GLib now keeps the Julian day only: dmy is cleared, the day, month
    ;; and year bits are stale until a getter recomputes them
    (is (= [0 1] [(:dmy d) (:julian d)]))
    (is (= [8 :january 2027] [(date/day d) (date/month d) (date/year d)]))
    (is (= [1 8 1 2027] [(:dmy d) (:day d) (:month d) (:year d)])))
  (testing "bits written from a map, read by C"
    (let [d (date/from-map {:dmy 1 :day 29 :month 2 :year 2024})]
      (is (true? (date/valid d)))
      (is (= [29 :february 2024] [(date/day d) (date/month d) (date/year d)]))
      (is (= :thursday (date/weekday d))))))

(deftest mistakes
  (let [e (err #(:gren (rgba/from-map {})))]
    (is (= :tapi/unknown-field (:type (ex-data e))))
    (is (re-find #"did you mean :green\?" (ex-message e))))
  (let [e (err #(rgba/from-map {:gren 1}))]
    (is (= :green (:did-you-mean (ex-data e)))))
  (is (= :tapi/bad-field-value (:type (ex-data (err #(rgba/from-map {:red "x"}))))))
  (is (re-find #"expected an integer" (ex-message (err #(rect/from-map {:x 1.5})))))
  (is (re-find #"from 0 to 63" (ex-message (err #(date/from-map {:day 64})))) "a 6-bit field")
  (is (re-find #"expected a map" (ex-message (err #(grect/from-map {:origin 3})))))
  (is (= :tapi/not-a-boxed (:type (ex-data (err #(rgba/to-string "red")))))))

;; libc: div returns a div_t by value; inet_ntoa takes a struct in_addr by
;; value. Called as generated code calls a C function that does.

(ffi/defcfn ^:private c-div "div" [:int :int] [:by-value [:struct [[:quot :int] [:rem :int]]]])
(ffi/defcfn ^:private c-inet-ntoa "inet_ntoa" [[:by-value [:struct [[:s-addr :uint32]]]]] :string)

(def ^:private div-t
  (boxed/record-type "div_t" 0 (ffi/layout [:struct [[:quot :int] [:rem :int]]])
                     {:quot {:kind :number :ffi :int :path :quot :writable? true}
                      :rem  {:kind :number :ffi :int :path :rem :writable? true}}))

(def ^:private in-addr
  (boxed/record-type "in_addr" 0 (ffi/layout [:struct [[:s-addr :uint32]]])
                     {:s-addr {:kind :number :ffi :uint32 :path :s-addr :writable? true}}))

(deftest structs-by-value
  (let [r (boxed/returning div-t (fn [p] (c-div p 17 5)))]
    (is (= {:quot 3 :rem 2} (boxed/fields r)))
    (is (= "div_t" (boxed/type-name r)) "a plain struct, with no GType"))
  (is (= "127.0.0.1" (boxed/call-with in-addr {:s-addr 0x0100007f} c-inet-ntoa)))
  (is (= "10.0.0.1" (boxed/call-with in-addr (boxed/from-map in-addr {:s-addr 0x0100000a})
                                     c-inet-ntoa))))

(deftest handles-are-released
  ;; memory of their own and boxed copies alike; a leak or a double free
  ;; shows under the stress application, this only exercises both paths
  (dotimes [_ 20000]
    (rect/union {:x 0 :y 0 :width 1 :height 1} {:x 1 :y 1 :width 1 :height 1})
    (rgba/copy (rgba/from-map {:red 1})))
  (System/gc)
  (ffi/drain-auto-arenas!)
  (is true))
