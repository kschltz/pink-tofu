;; Pink Tofu — dev/user.clj
;; REPL helpers for development. Loaded automatically by `clj -M:dev`.

(ns user
  "User namespace for Pink Tofu REPL.
   Provides convenience helpers for development."
  (:require [pink-tofu.core :as core]))

(defn welcome
  "Print welcome message and verify core loads."
  []
  (println "Pink Tofu REPL ready.")
  (println (core/hello)))

(defn reload
  "Reload core namespace."
  []
  (require 'pink-tofu.core :reload)
  (println "Core reloaded."))
