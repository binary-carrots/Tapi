(ns runner
  "jolt -A:dev run -m runner"
  (:require [clojure.test :as t]
            tapi.names-test
            tapi.gir-test
            tapi.types-test
            tapi.gen-test
            tapi.core-test
            tapi.ownership-test
            tapi.signal-leak-test
            tapi.property-test
            tapi.abi-test
            tapi.layout-test
            tapi.boxed-test
            tapi.support-test tapi.class-test tapi.variant-test tapi.optional-test tapi.output-test tapi.array-test tapi.error-test tapi.callback-test))

(defn -main [& _]
  (let [r (t/run-tests 'tapi.names-test 'tapi.gir-test 'tapi.types-test 'tapi.gen-test 'tapi.core-test 'tapi.ownership-test 'tapi.signal-leak-test 'tapi.property-test 'tapi.abi-test 'tapi.layout-test 'tapi.boxed-test 'tapi.support-test 'tapi.class-test 'tapi.variant-test 'tapi.optional-test 'tapi.output-test 'tapi.array-test 'tapi.error-test 'tapi.callback-test)]
    (when (pos? (+ (:fail r) (:error r)))
      (System/exit 1))))
