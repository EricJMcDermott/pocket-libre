// Handles for native objects that several threads may use while one of them
// closes it.
//
// Java holds a number, never a pointer: a call with the handle of something
// already closed finds nothing instead of freed memory. Closing refuses new
// calls, asks running ones to stop, and frees only when the last has returned.

#pragma once

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <unordered_map>

template <typename T>
class Sessions {
  public:
    struct Session {
        explicit Session(T * object) : object(object) {}
        T * const object;
        std::atomic<bool> cancel{false};
        bool stopped() const { return cancel || closing; }

      private:
        friend class Sessions;
        std::mutex mutex;
        std::condition_variable idle;
        int calls = 0;
        std::atomic<bool> closing{false};
    };

    // One call in progress. Tests false when the handle is closed or closing.
    class Call {
      public:
        explicit Call(std::shared_ptr<Session> s) : session(std::move(s)) {
            if (session == nullptr) return;
            std::lock_guard<std::mutex> lock(session->mutex);
            if (session->closing) session = nullptr; else ++session->calls;
        }
        ~Call() {
            if (session == nullptr) return;
            std::lock_guard<std::mutex> lock(session->mutex);
            if (--session->calls == 0) session->idle.notify_all();
        }
        Call(const Call &) = delete;
        Call & operator=(const Call &) = delete;
        explicit operator bool() const { return session != nullptr; }
        Session * operator->() const { return session.get(); }
        Session * get() const { return session.get(); }

      private:
        std::shared_ptr<Session> session;
    };

    int64_t add(T * object) {
        std::lock_guard<std::mutex> lock(mutex);
        open.emplace(++last, std::make_shared<Session>(object));
        return last;
    }

    std::shared_ptr<Session> find(int64_t handle) {
        std::lock_guard<std::mutex> lock(mutex);
        auto it = open.find(handle);
        return it == open.end() ? nullptr : it->second;
    }

    // Returns once nothing uses the object any more and `release` has freed it.
    template <typename F>
    void close(int64_t handle, F release) {
        std::shared_ptr<Session> session;
        {
            std::lock_guard<std::mutex> lock(mutex);
            auto it = open.find(handle);
            if (it == open.end()) return;
            session = std::move(it->second);
            open.erase(it);
        }
        {
            std::unique_lock<std::mutex> lock(session->mutex);
            session->closing = true;
            session->idle.wait(lock, [&] { return session->calls == 0; });
        }
        release(session->object);
    }

  private:
    std::mutex mutex;
    std::unordered_map<int64_t, std::shared_ptr<Session>> open;
    int64_t last = 0;
};
