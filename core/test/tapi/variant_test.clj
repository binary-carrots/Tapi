(ns tapi.variant-test
  "tapi.variant: Clojure values to GVariants and back, against libglib."
  (:require [clojure.test :refer [deftest is testing]]
            [jolt.ffi :as ffi]
            [tapi.variant :as v]))

(ffi/defcfn ^:private is-floating "g_variant_is_floating" [:pointer] :int)

(defn- thrown-data [f]
  (try (f) nil (catch Exception e (ex-data e))))

(deftest typed-round-trips
  (doseq [[t x out] [["b" true true]
                     ["b" nil false]                 ; truthiness
                     ["y" 255 255]
                     ["n" -32768 -32768]
                     ["q" 65535 65535]
                     ["i" -5 -5]
                     ["u" 4294967295 4294967295]
                     ["x" -9223372036854775808 -9223372036854775808]
                     ["t" 18446744073709551615 18446744073709551615]
                     ["h" 3 3]
                     ["d" 1 1.0]
                     ["s" "héllo" "héllo"]
                     ["s" :kw "kw"]
                     ["o" "/org/example/Thing" "/org/example/Thing"]
                     ["g" "a{sv}" "a{sv}"]
                     ["v" 5 5]
                     ["ms" nil nil]
                     ["ms" "x" "x"]
                     ["as" ["a" "b"] ["a" "b"]]
                     ["as" [] []]
                     ["ay" '(1 2) [1 2]]
                     ["(sib)" ["x" 1 false] ["x" 1 false]]
                     ["()" [] []]
                     ["a{si}" {"a" 1 :b 2} {"a" 1 "b" 2}]
                     ["a{sv}" {"n" 1 "s" "x"} {"n" 1 "s" "x"}]
                     ["{sd}" ["k" 2] ["k" 2.0]]
                     ["aai" [[1] [2 3]] [[1] [2 3]]]]]
    (let [h (v/new t x)]
      (is (= t (v/type-string h)) (pr-str [t x]))
      (is (= out @h) (pr-str [t x]))
      (is (= out (v/value h)) (pr-str [t x])))))

(deftest inferred-types
  (doseq [[x t] [[true "b"] [1 "x"] [1.5 "d"] ["s" "s"] [:k "s"]
                 [[1 2] "ax"] [["a"] "as"] [[1 "a"] "av"] [[[1] [2]] "aax"]
                 [{"a" 1} "a{sv}"] [{:a [1]} "a{sv}"] [{1 "x"} "a{xv}"]]]
    (is (= t (v/type-string (v/new x))) (pr-str x)))
  (testing "a handle keeps its own type"
    (let [h (v/new "i" 1)]
      (is (identical? h (v/new h)))
      (is (identical? h (v/new "i" h)))
      (is (= "ai" (v/type-string (v/new [h h]))))
      (is (= "av" (v/type-string (v/new [h "x"]))))))
  (testing "indefinite types infer what they leave open"
    (is (= "x" (v/type-string (v/new "*" 1))))
    (is (= "s" (v/type-string (v/new "?" "a"))))
    (is (= "ax" (v/type-string (v/new "a*" [1 2]))))
    (is (= "(sx)" (v/type-string (v/new "(s*)" ["a" 1]))))
    (is (= "i" (v/type-string (v/new "*" (v/new "i" 1)))))
    (is (= :tapi/bad-variant-value (:type (thrown-data #(v/new "?" [1])))) "? is basic only")))

(deftest handles
  (testing "= is g_variant_equal: type and value"
    (is (= (v/new "i" 1) (v/new "i" 1)))
    (is (not= (v/new "i" 1) (v/new "x" 1)))
    (is (not= (v/new "i" 1) 1))
    (is (= 1 (count (set [(v/new {"a" 1}) (v/new {"a" 1})])))))
  (testing "printing"
    (is (= "#GIVariant[('x', 1)]" (str (v/new "(si)" ["x" 1]))))
    (is (= "#GIVariant[uint32 7]" (pr-str (v/new "u" 7))))
    (is (= "[1, 2]" (v/print (v/new "ai" [1 2]))))
    (is (= "[int64 1, 2]" (v/print (v/new [1 2]) true))))
  (testing "parse reads GVariant text"
    (is (= (v/new "a{sv}" {"a" (v/new "i" 1)}) (v/parse "{'a': <1>}")))
    (is (= "u" (v/type-string (v/parse "u" "7"))))
    (is (= :tapi/gerror (:type (thrown-data #(v/parse "[1,"))))))
  (testing "NULL is nil"
    (is (nil? (v/take 0)))
    (is (nil? (v/borrow 0)))
    (is (nil? (v/value nil)))))

(deftest for-generated-code
  (testing "call-with lends C a sunk value for the call, NULL for nil"
    (is (= 0 (v/call-with nil identity)))
    (is (= [false "s"] (v/call-with "x" (fn [p] [(not (zero? (is-floating p)))
                                                   (v/type-string (v/borrow p))]))))
    (let [h (v/new "i" 1)]
      (is (= (v/ptr h) (v/call-with h identity)) "a handle lends its own pointer")))
  (testing "floating answers a new value C may sink"
    (let [p (v/floating "i" 3)]
      (is (not (zero? (is-floating p))))
      (is (= 3 @(v/take p))))))

(deftest errors
  (testing "values that do not fit the type"
    (doseq [[t x] [["i" "x"] ["y" 256] ["y" -1] ["u" -1] ["d" "1"] ["s" 1]
                   ["o" "not/a/path"] ["g" "zz"] ["as" "ab"] ["as" [1]]
                   ["(ii)" [1]] ["(ii)" {1 2}] ["a{si}" [1]] ["{si}" [1]]
                   ["i" (v/new "x" 1)] ["a*" [1 "x"]]]]
      (is (= :tapi/bad-variant-value (:type (thrown-data #(v/new t x)))) (pr-str [t x]))))
  (is (= {:type :tapi/bad-variant-value :variant-type "y" :value 300
          :expected "an integer from 0 to 255"}
         (thrown-data #(v/new "y" 300))))
  (testing "values with no type to infer"
    (doseq [x [nil [] {} {"a" 1 2 3} (Object.)]]
      (is (= :tapi/bad-variant-value (:type (thrown-data #(v/new x)))) (pr-str x)))
    (is (re-find #"maybe type" (ex-message (try (v/new nil) (catch Exception e e)))))
    (is (= :tapi/bad-variant-value (:type (thrown-data #(v/new "a*" [])))) "an empty indefinite array")
    (is (= :tapi/bad-variant-value (:type (thrown-data #(v/new "m*" nil))))))
  (testing "type strings"
    (is (= {:type :tapi/bad-variant-type :variant-type "zz"} (thrown-data #(v/new "zz" 1))))
    (is (re-find #"\"\(ii\)\"" (ex-message (try (v/new "ii" 1) (catch Exception e e))))
        "several types: suggests a tuple")
    (is (= :tapi/bad-variant-type (:type (thrown-data #(v/new "" 1)))))
    (is (= :tapi/bad-variant-type (:type (thrown-data #(v/new 5 1))))))
  (is (= :tapi/not-a-variant (:type (thrown-data #(v/ptr 5))))))
