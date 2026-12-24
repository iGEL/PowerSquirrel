(ns hub.mqtt-test
  (:require [clojure.test :refer [deftest is testing]]
            [hub.mqtt :as mqtt])
  (:import (org.eclipse.paho.mqttv5.common MqttException)))

(defn- run-retry
  "Runs retry-with-backoff over `f`, recording the sleeps instead of sleeping."
  [f]
  (let [sleeps (atom [])
        result (mqtt/retry-with-backoff
                f
                {:initial-ms 1000
                 :max-ms 4000
                 :sleep! #(swap! sleeps conj %)
                 :on-retry (fn [_e _delay-ms])})]
    {:result result :sleeps @sleeps}))

(defn- failing-n-times
  "A thunk that throws an MqttException `n` times, then returns `value`."
  [n value]
  (let [calls (atom 0)]
    (fn []
      (if (< (swap! calls inc) (inc n))
        (throw (MqttException. (int MqttException/REASON_CODE_CLIENT_EXCEPTION)))
        value))))

(deftest retry-with-backoff
  (testing "succeeds on the first attempt without sleeping"
    (is (= {:result :ok :sleeps []} (run-retry (constantly :ok)))))

  (testing "a nil return counts as success"
    (is (= {:result nil :sleeps []} (run-retry (constantly nil)))))

  (testing "retries MQTT failures with doubling delay, capped at max-ms"
    (is (= {:result :ok :sleeps [1000 2000 4000 4000 4000]}
           (run-retry (failing-n-times 5 :ok)))))

  (testing "other exceptions propagate without retrying"
    (is (thrown? IllegalStateException
                 (run-retry #(throw (IllegalStateException. "bug")))))))
