// Finds which parts of a frame changed since the previous one, by comparing fixed-size tiles,
// and describes them as a short list of rectangles. Pure C++ with no Android dependencies, so
// it can be unit-tested on the build machine (scripts/native-unit-test.sh).

#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

namespace linkdesk {

struct Region {
  uint32_t x;
  uint32_t y;
  uint32_t width;
  uint32_t height;

  bool operator==(const Region& other) const
  {
    return x == other.x && y == other.y && width == other.width && height == other.height;
  }
};

// Tracks the frame last sent to the display (the "shadow") and updates it tile by tile.
class TileDiff {
 public:
  static constexpr uint32_t kTileSize = 32;
  static constexpr size_t kBytesPerPixel = 4;

  void reset(uint32_t width, uint32_t height)
  {
    width_ = width;
    height_ = height;
    tilesX_ = (width + kTileSize - 1) / kTileSize;
    tilesY_ = (height + kTileSize - 1) / kTileSize;
    state_.assign(static_cast<size_t>(tilesX_) * tilesY_, kUnchecked);
  }

  // Compares the tiles overlapping `area` between `frame` and `shadow`, and copies the tiles that
  // differ into `shadow`. Tiles already compared since the last takeRegions() are skipped.
  void compare(const uint8_t* frame, size_t frameStride, uint8_t* shadow, size_t shadowStride,
               const Region& area)
  {
    if (area.x >= width_ || area.y >= height_ || area.width == 0 || area.height == 0) return;
    const uint32_t right = std::min(width_, area.x + area.width);
    const uint32_t bottom = std::min(height_, area.y + area.height);
    for (uint32_t ty = area.y / kTileSize; ty <= (bottom - 1) / kTileSize; ++ty) {
      for (uint32_t tx = area.x / kTileSize; tx <= (right - 1) / kTileSize; ++tx) {
        uint8_t& state = state_[static_cast<size_t>(ty) * tilesX_ + tx];
        if (state != kUnchecked) continue;
        state = compareTile(frame, frameStride, shadow, shadowStride, tx, ty) ? kChanged : kSame;
      }
    }
  }

  // Turns the changed tiles into at most `maxRegions` rectangles and clears the comparison state.
  // Returns false when they cannot be described in that many, so the whole frame must be sent.
  // `regions` is empty when nothing changed.
  bool takeRegions(size_t maxRegions, std::vector<Region>& regions)
  {
    regions.clear();
    bool fits = mergeRuns(maxRegions, regions);
    if (!fits) fits = mergeRowBands(maxRegions, regions);
    std::fill(state_.begin(), state_.end(), kUnchecked);
    return fits;
  }

 private:
  static constexpr uint8_t kUnchecked = 0;
  static constexpr uint8_t kSame = 1;
  static constexpr uint8_t kChanged = 2;

  bool compareTile(const uint8_t* frame, size_t frameStride, uint8_t* shadow, size_t shadowStride,
                   uint32_t tx, uint32_t ty) const
  {
    const uint32_t x = tx * kTileSize;
    const uint32_t y = ty * kTileSize;
    const size_t rowBytes = std::min(kTileSize, width_ - x) * kBytesPerPixel;
    const uint32_t rows = std::min(kTileSize, height_ - y);
    const size_t offset = x * kBytesPerPixel;
    for (uint32_t row = 0; row < rows; ++row) {
      const uint8_t* source = frame + (y + row) * frameStride + offset;
      uint8_t* target = shadow + (y + row) * shadowStride + offset;
      if (std::memcmp(source, target, rowBytes) == 0) continue;
      // Rows above this one are identical; copy the rest of the tile.
      for (; row < rows; ++row) {
        std::memcpy(shadow + (y + row) * shadowStride + offset, frame + (y + row) * frameStride + offset,
                    rowBytes);
      }
      return true;
    }
    return false;
  }

  bool changed(uint32_t tx, uint32_t ty) const
  {
    return state_[static_cast<size_t>(ty) * tilesX_ + tx] == kChanged;
  }

  Region toPixels(uint32_t tx, uint32_t ty, uint32_t tilesWide, uint32_t tilesHigh) const
  {
    const uint32_t x = tx * kTileSize;
    const uint32_t y = ty * kTileSize;
    return {x, y, std::min(tilesWide * kTileSize, width_ - x), std::min(tilesHigh * kTileSize, height_ - y)};
  }

  // Horizontal runs of changed tiles in each tile row, extended downwards while the next row has
  // a run with exactly the same columns.
  bool mergeRuns(size_t maxRegions, std::vector<Region>& regions) const
  {
    struct Run {
      uint32_t first;
      uint32_t end;
      uint32_t firstRow;
      uint32_t rows;
    };
    std::vector<Run> open;
    std::vector<Run> next;
    std::vector<Run> closed;
    for (uint32_t ty = 0; ty < tilesY_; ++ty) {
      next.clear();
      for (uint32_t tx = 0; tx < tilesX_;) {
        if (!changed(tx, ty)) {
          ++tx;
          continue;
        }
        const uint32_t first = tx;
        while (tx < tilesX_ && changed(tx, ty)) ++tx;
        auto above = std::find_if(open.begin(), open.end(),
                                  [&](const Run& run) { return run.first == first && run.end == tx; });
        if (above != open.end()) {
          next.push_back({first, tx, above->firstRow, above->rows + 1});
          open.erase(above);
        } else {
          next.push_back({first, tx, ty, 1});
        }
      }
      closed.insert(closed.end(), open.begin(), open.end());
      open.swap(next);
      if (closed.size() + open.size() > maxRegions) return false;
    }
    closed.insert(closed.end(), open.begin(), open.end());
    for (const Run& run : closed) regions.push_back(toPixels(run.first, run.firstRow, run.end - run.first, run.rows));
    return true;
  }

  // Coarser fallback: one rectangle per tile row spanning its changed tiles, merged downwards
  // while consecutive rows span the same columns.
  bool mergeRowBands(size_t maxRegions, std::vector<Region>& regions) const
  {
    regions.clear();
    bool haveBand = false;
    uint32_t bandFirst = 0;
    uint32_t bandEnd = 0;
    uint32_t bandRow = 0;
    uint32_t bandRows = 0;
    auto closeBand = [&]() {
      if (haveBand) regions.push_back(toPixels(bandFirst, bandRow, bandEnd - bandFirst, bandRows));
      haveBand = false;
    };
    for (uint32_t ty = 0; ty < tilesY_; ++ty) {
      uint32_t first = tilesX_;
      uint32_t end = 0;
      for (uint32_t tx = 0; tx < tilesX_; ++tx) {
        if (!changed(tx, ty)) continue;
        first = std::min(first, tx);
        end = tx + 1;
      }
      if (end == 0) {
        closeBand();
        continue;
      }
      if (haveBand && first == bandFirst && end == bandEnd && bandRow + bandRows == ty) {
        ++bandRows;
        continue;
      }
      closeBand();
      haveBand = true;
      bandFirst = first;
      bandEnd = end;
      bandRow = ty;
      bandRows = 1;
    }
    closeBand();
    if (regions.size() > maxRegions) {
      regions.clear();
      return false;
    }
    return true;
  }

  uint32_t width_ = 0;
  uint32_t height_ = 0;
  uint32_t tilesX_ = 0;
  uint32_t tilesY_ = 0;
  std::vector<uint8_t> state_;
};

}  // namespace linkdesk
