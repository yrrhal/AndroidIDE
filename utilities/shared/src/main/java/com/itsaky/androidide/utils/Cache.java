/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.itsaky.androidide.utils;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thread-safe bounded LRU cache mapping a file + an arbitrary key to a value. When a file's
 * modification timestamp advances, all cached keys associated with that file are evicted.
 */
public class Cache<K, V> {

  public static final int DEFAULT_MAX_ENTRIES = 1024;

  private static final Logger LOG = LoggerFactory.getLogger(Cache.class);
  // Cannot access FileManager from this module
  private static volatile Object FileManager_INSTANCE;
  private static volatile Method FileManager_getLastModified;
  private static volatile boolean fileManagerReflectionFailed;

  private final Object lock = new Object();
  private final int maxEntries;
  private final Function<Path, Instant> lastModifiedProvider;
  private final Supplier<Instant> clock;
  private final LinkedHashMap<Key<K>, Value> map;

  public Cache() {
    this(DEFAULT_MAX_ENTRIES);
  }

  public Cache(int maxEntries) {
    this(maxEntries, Cache::getLastModified, Instant::now);
  }

  Cache(int maxEntries, Function<Path, Instant> lastModifiedProvider, Supplier<Instant> clock) {
    if (maxEntries <= 0) {
      throw new IllegalArgumentException("maxEntries must be > 0, got " + maxEntries);
    }
    this.maxEntries = maxEntries;
    this.lastModifiedProvider =
        Objects.requireNonNull(lastModifiedProvider, "lastModifiedProvider");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.map =
        new LinkedHashMap<Key<K>, Value>(Math.min(maxEntries, 16), 0.75f, true) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<Key<K>, Value> eldest) {
            return size() > Cache.this.maxEntries;
          }
        };
  }

  public boolean has(Path file, K k) {
    return !needs(file, k);
  }

  public boolean needs(Path file, K k) {
    final Key<K> key = new Key<>(file, k);
    final Value value;
    synchronized (lock) {
      value = map.get(key);
    }
    if (value == null) {
      return true;
    }

    final Instant modified = lastModifiedProvider.apply(file);
    if (modified != null && value.created.isBefore(modified)) {
      evictStaleForFile(file, modified);
      return true;
    }
    return false;
  }

  public V getOrLoad(Path file, K k, Supplier<V> loader) {
    final Key<K> key = new Key<>(file, k);
    final Value value;
    synchronized (lock) {
      value = map.get(key);
    }
    if (value != null) {
      final Instant modified = lastModifiedProvider.apply(file);
      if (modified == null || !value.created.isBefore(modified)) {
        return value.value;
      }
      evictStaleForFile(file, modified);
    }

    final V loaded = loader.get();
    load(file, k, loaded);
    return loaded;
  }

  private void evictStaleForFile(Path file, Instant modified) {
    synchronized (lock) {
      map.entrySet()
          .removeIf(
              entry ->
                  Objects.equals(entry.getKey().file, file)
                      && entry.getValue().created.isBefore(modified));
    }
  }

  private static Instant getLastModified(Path file) {
    if (initProjectManagerInstance()) {
      try {
        return (Instant) FileManager_getLastModified.invoke(FileManager_INSTANCE, file);
      } catch (Throwable err) {
        LOG.error("Cannot get last modified from FileManager", err);
      }
    }

    try {
      if (file != null && Files.exists(file)) {
        return Files.getLastModifiedTime(file).toInstant();
      }
    } catch (Throwable err) {
      LOG.debug("Cannot read last modified time from disk for {}", file, err);
    }
    return Instant.now();
  }

  private static boolean initProjectManagerInstance() {
    if (FileManager_INSTANCE != null && FileManager_getLastModified != null) {
      return true;
    }
    if (fileManagerReflectionFailed) {
      return false;
    }
    synchronized (Cache.class) {
      if (FileManager_INSTANCE != null && FileManager_getLastModified != null) {
        return true;
      }
      if (fileManagerReflectionFailed) {
        return false;
      }
      try {
        final var klass = Class.forName("com.itsaky.androidide.projects.FileManager");
        final var field = klass.getDeclaredField("INSTANCE");
        field.setAccessible(true);

        final var instance = field.get(null);
        final var method = klass.getDeclaredMethod("getLastModified", Path.class);
        method.setAccessible(true);

        FileManager_INSTANCE = instance;
        FileManager_getLastModified = method;
        return true;
      } catch (Throwable err) {
        fileManagerReflectionFailed = true;
        LOG.debug("Cannot reflect FileManager INSTANCE; falling back to disk timestamps", err);
        return false;
      }
    }
  }

  public void load(Path file, K k, V v) {
    final Key<K> key = new Key<>(file, k);
    final Value value = new Value(v, clock.get());
    synchronized (lock) {
      map.put(key, value);
    }
  }

  public V get(Path file, K k) {
    final Key<K> key = new Key<>(file, k);
    final Value val;
    synchronized (lock) {
      val = map.get(key);
    }
    if (val == null) {
      throw new IllegalArgumentException(k + " is not in map");
    }

    return val.value;
  }

  public void invalidate(Path file) {
    synchronized (lock) {
      map.keySet().removeIf(entryKey -> Objects.equals(entryKey.file, file));
    }
  }

  public void clear() {
    synchronized (lock) {
      map.clear();
    }
  }

  public void trimToSize(int maxSize) {
    if (maxSize < 0) {
      throw new IllegalArgumentException("maxSize must be >= 0, got " + maxSize);
    }
    synchronized (lock) {
      if (maxSize == 0) {
        map.clear();
        return;
      }
      final Iterator<Map.Entry<Key<K>, Value>> iterator = map.entrySet().iterator();
      while (map.size() > maxSize && iterator.hasNext()) {
        iterator.next();
        iterator.remove();
      }
    }
  }

  public int size() {
    synchronized (lock) {
      return map.size();
    }
  }

  public int getMaxEntries() {
    return maxEntries;
  }

  private static class Key<K> {
    final Path file;
    final K key;

    Key(Path file, K key) {
      this.file = file;
      this.key = key;
    }

    @Override
    public int hashCode() {
      return Objects.hash(file, key);
    }

    @SuppressWarnings("rawtypes")
    @Override
    public boolean equals(Object other) {
      if (other == null || other.getClass() != Cache.Key.class) return false;
      Key that = (Cache.Key) other;
      return Objects.equals(this.key, that.key) && Objects.equals(this.file, that.file);
    }
  }

  private class Value {
    final V value;
    final Instant created;

    Value(V value, Instant created) {
      this.value = value;
      this.created = created;
    }
  }
}
