(ns hub.mqtt
  "MQTT ingestion via the Eclipse Paho v5 client. Subscribes to `posq/#` and
   forwards every message payload to the supplied handler."
  (:require [taoensso.telemere :as t])
  (:import (java.nio.charset StandardCharsets)
           (org.eclipse.paho.mqttv5.client MqttCallback MqttClient MqttConnectionOptions)
           (org.eclipse.paho.mqttv5.client.persist MemoryPersistence)
           (org.eclipse.paho.mqttv5.common MqttException)))

(def ^:const client-id "posq-hub")
(def ^:const topic "posq/#")
(def ^:const qos-at-most-once 0)
(def ^:const initial-retry-ms 1000)
(def ^:const max-retry-ms 30000)

(defn retry-with-backoff
  "Calls `(f)` until it returns without throwing an MqttException and returns
   its value. Between attempts it calls `(on-retry exception delay-ms)` and
   `(sleep! delay-ms)`; the delay doubles from `initial-ms` up to `max-ms`.
   Any other exception propagates."
  [f {:keys [initial-ms max-ms sleep! on-retry]}]
  (loop [delay-ms initial-ms]
    (let [result (try
                   {:value (f)}
                   (catch MqttException e
                     {:error e}))]
      (if (contains? result :value)
        (:value result)
        (do (on-retry (:error result) delay-ms)
            (sleep! delay-ms)
            (recur (min max-ms (* 2 delay-ms))))))))

(defn connect
  "Connects to the broker and subscribes to `posq/#`, routing each message to
   `(message-handler topic ^bytes payload)`. Returns the connected MqttClient.
   Paho's automatic reconnect only covers drops after a successful connect,
   so the first connect is retried here: the broker may not be up yet when the
   hub starts (compose `depends_on` doesn't wait for readiness). Blocks until
   connected. Reconnects automatically after a drop and re-subscribes on
   reconnect."
  ^MqttClient [{:keys [host port user password]} message-handler]
  (let [uri (str "tcp://" host ":" port)
        client (MqttClient. uri client-id (MemoryPersistence.))
        opts (doto (MqttConnectionOptions.)
               (.setAutomaticReconnect true)
               (.setCleanStart true)
               (.setKeepAliveInterval 5))]
    (when (and user password)
      (.setUserName opts user)
      (.setPassword opts (.getBytes ^String password StandardCharsets/UTF_8)))
    ;; host/user default to localhost/anonymous when the MQTT_* env vars are
    ;; unset, so log the resolved target before a connect failure can throw.
    (t/log! :info (str "connecting to " uri
                       (if (and user password) (str " as " user) " anonymously")))
    (.setCallback client
                  (reify MqttCallback
                    (messageArrived [_ topic message]
                      (message-handler topic (.getPayload message)))
                    (connectComplete [_ reconnect _server-uri]
                      (when reconnect
                        (.subscribe client topic (int qos-at-most-once))))
                    (disconnected [_ _response])
                    (deliveryComplete [_ _token])
                    (mqttErrorOccurred [_ exception]
                      (t/log! {:level :error :error exception} "mqtt error"))
                    (authPacketArrived [_ _reason-code _properties])))
    (retry-with-backoff
     #(.connect client opts)
     {:initial-ms initial-retry-ms
      :max-ms max-retry-ms
      :sleep! (fn [^long ms] (Thread/sleep ms))
      :on-retry (fn [e delay-ms]
                  (t/log! {:level :warn :error e}
                          (str "connecting to " uri " failed, retrying in "
                               delay-ms " ms")))})
    (.subscribe client topic (int qos-at-most-once))
    client))

(defn disconnect [^MqttClient client]
  (when (.isConnected client)
    (.disconnect client))
  (.close client))
