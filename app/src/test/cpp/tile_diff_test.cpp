// Unit tests for tile_diff.h. Run with scripts/native-unit-test.sh.

#include "tile_diff.h"

#include <cstdio>
#include <cstdlib>
#include <vector>

using linkdesk::Region;
using linkdesk::TileDiff;

namespace {

int g_failures = 0;

void check(bool condition, const char* what, int line)
{
  if (condition) return;
  std::fprintf(stderr, "FAIL line %d: %s\n", line, what);
  ++g_failures;
}
#define CHECK(condition) check((condition), #condition, __LINE__)

struct Image {
  uint32_t width;
  uint32_t height;
  size_t stride;
  std::vector<uint8_t> pixels;

  Image(uint32_t w, uint32_t h, size_t padding = 0)
      : width(w), height(h), stride(w * 4 + padding), pixels(stride * h, 0) {}

  uint8_t* at(uint32_t x, uint32_t y) { return pixels.data() + y * stride + x * 4; }
  void set(uint32_t x, uint32_t y, uint8_t value) { at(x, y)[0] = value; }
};

std::vector<Region> diff(TileDiff& tiles, Image& frame, Image& shadow, size_t maxRegions, bool* fits = nullptr)
{
  tiles.compare(frame.pixels.data(), frame.stride, shadow.pixels.data(), shadow.stride,
                {0, 0, frame.width, frame.height});
  std::vector<Region> regions;
  const bool ok = tiles.takeRegions(maxRegions, regions);
  if (fits != nullptr) *fits = ok;
  return regions;
}

void unchangedFrameHasNoRegions()
{
  Image frame(100, 50), shadow(100, 50, 64);
  TileDiff tiles;
  tiles.reset(100, 50);
  bool fits = false;
  CHECK(diff(tiles, frame, shadow, 128, &fits).empty());
  CHECK(fits);
}

void oneChangedPixelGivesItsTileAndUpdatesShadow()
{
  Image frame(100, 100), shadow(100, 100, 64);
  frame.set(40, 70, 9);
  TileDiff tiles;
  tiles.reset(100, 100);
  auto regions = diff(tiles, frame, shadow, 128);
  CHECK(regions.size() == 1);
  CHECK(regions[0] == (Region{32, 64, 32, 32}));
  CHECK(shadow.at(40, 70)[0] == 9);
  CHECK(diff(tiles, frame, shadow, 128).empty());
}

void edgeTilesAreClippedToTheFrame()
{
  Image frame(100, 50), shadow(100, 50);
  frame.set(99, 49, 1);
  TileDiff tiles;
  tiles.reset(100, 50);
  auto regions = diff(tiles, frame, shadow, 128);
  CHECK(regions.size() == 1);
  CHECK(regions[0] == (Region{96, 32, 4, 18}));
}

void stackedTilesMergeIntoOneRegion()
{
  Image frame(128, 128), shadow(128, 128);
  frame.set(33, 1, 1);
  frame.set(65, 40, 1);
  frame.set(33, 40, 1);
  frame.set(65, 1, 1);
  TileDiff tiles;
  tiles.reset(128, 128);
  auto regions = diff(tiles, frame, shadow, 128);
  CHECK(regions.size() == 1);
  CHECK(regions[0] == (Region{32, 0, 64, 64}));
}

void comparisonStaysInsideTheGivenArea()
{
  Image frame(128, 128), shadow(128, 128);
  frame.set(5, 5, 1);
  frame.set(100, 100, 1);
  TileDiff tiles;
  tiles.reset(128, 128);
  tiles.compare(frame.pixels.data(), frame.stride, shadow.pixels.data(), shadow.stride, {90, 90, 20, 20});
  std::vector<Region> regions;
  CHECK(tiles.takeRegions(128, regions));
  CHECK(regions.size() == 1);
  CHECK(regions[0] == (Region{96, 96, 32, 32}));
  CHECK(shadow.at(5, 5)[0] == 0);
}

void tooManyRegionsFallBackToRowBandsThenToWholeFrame()
{
  Image frame(256, 64), shadow(256, 64);
  // A checkerboard of changed tiles: 8 separate runs over 2 tile rows.
  for (uint32_t tx = 0; tx < 8; ++tx) frame.set(tx * 32, ((tx % 2) * 32), 1);
  TileDiff tiles;
  tiles.reset(256, 64);
  bool fits = false;
  auto bands = diff(tiles, frame, shadow, 4, &fits);
  CHECK(fits);
  CHECK(bands.size() == 2);
  CHECK(bands[0] == (Region{0, 0, 224, 32}));
  CHECK(bands[1] == (Region{32, 32, 224, 32}));

  Image next(256, 64);
  for (uint32_t tx = 0; tx < 8; ++tx) next.set(tx * 32, ((tx % 2) * 32), 2);
  diff(tiles, next, shadow, 1, &fits);
  CHECK(!fits);
}

}  // namespace

int main()
{
  unchangedFrameHasNoRegions();
  oneChangedPixelGivesItsTileAndUpdatesShadow();
  edgeTilesAreClippedToTheFrame();
  stackedTilesMergeIntoOneRegion();
  comparisonStaysInsideTheGivenArea();
  tooManyRegionsFallBackToRowBandsThenToWholeFrame();
  if (g_failures != 0) return EXIT_FAILURE;
  std::puts("tile_diff: all tests passed");
  return EXIT_SUCCESS;
}
