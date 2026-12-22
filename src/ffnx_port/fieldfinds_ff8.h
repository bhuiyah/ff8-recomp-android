// fieldfinds_ff8.h - what there is to find in the field now (fieldfinds_ff8.cpp), for the Map tab.
#pragma once
#include <vector>

enum { FIND_GIVES = 1, FIND_CARDS = 2, FIND_TALKS = 3, FIND_STORY = 4 };   // 4: the story goes on here (a line walked over)
struct FieldFind { int kind, x, y, z = 0, tri = -1; };   // field units: the ground plane, the height; walkmesh triangle (-1 not known)

void ff8_field_finds(int field, std::vector<FieldFind> &out);
bool ff8_draw_point_empty(int id);      // DRAWPOINT's number, 1 on
