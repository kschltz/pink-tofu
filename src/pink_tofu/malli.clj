;; Pink Tofu — malli instrumentation helper
;; Provides fn instrumentation with :input/:output schemas for protocol I/O.
;;
;; Usage:
;;   (require '[pink-tofu.malli :as m])
;;   ;; For single arg:
;;   (def greet-fn (m/instrument {:input :string :output :string} greet))
;;   ;; For multiple args (use :tuple or :cat):
;;   (def add-fn (m/instrument {:input [:tuple :int :int] :output :int} +))
;;
;; Enable instrumentation in dev/test by requiring this ns.
;; In production, bind *instrumentation-enabled* to false for no-op.

(ns pink-tofu.malli
  "Malli-based function instrumentation for protocol I/O validation."
  (:require [malli.core :as mc]
            [malli.error :as me]))

(def ^:dynamic *instrumentation-enabled*
  "When true, instrumented functions validate inputs/outputs.
   Bind to false in production for no-op behavior."
  true)

(defn instrument
  "Wrap a function with malli schema validation for :input and :output.

   opts map:
     :input  - malli schema for function arguments
               - For single arg: use a simple schema like :string, :int
               - For multiple args: use [:tuple :int :int] or [:cat :int :int]
     :output - malli schema for return value

   The args are always converted to a vector before validation, so use
   :tuple/:cat for multi-arg fns.

   Example:
     (def add (instrument {:input [:tuple :int :int] :output :int} +))
     (add 1 2) ;=> 3
     (add \"a\" \"b\") ;=> throws validation error"
  [opts f]
  (if (not *instrumentation-enabled*)
    f
    (let [{:keys [input output]} opts
          input-validator (when input (mc/validator input))
          output-validator (when output (mc/validator output))]
      (fn [& args]
        (when (and input-validator input)
          (let [args-vector (vec args)]
            (when-not (input-validator args-vector)
              (let [err (me/humanize (mc/explain input args-vector))]
                (throw (ex-info "Input validation failed" {:schema input :args args :errors err}))))))
        (let [result (apply f args)]
          (when (and output-validator output)
            (when-not (output-validator result)
              (let [err (me/humanize (mc/explain output result))]
                (throw (ex-info "Output validation failed" {:schema output :result result :errors err})))))
          result)))))

(defn validate
  "Validate a value against a malli schema. Returns the value if valid,
   or throws an exception with validation errors if invalid."
  [schema value]
  (let [validator (mc/validator schema)]
    (if (validator value)
      value
      (let [err (me/humanize (mc/explain schema value))]
        (throw (ex-info "Validation failed" {:schema schema :value value :errors err}))))))
