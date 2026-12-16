// fieldfinds_ff8.h - what there is to find in the field now (fieldfinds_ff8.cpp), for the Map tab.
#pragma once
#include <vector>

enum { FIND_GIVES = 1, FIND_CARDS = 2, FIND_TALKS = 3 };
struct FieldFind { int kind, x, y; };   // field units, the ground plane

void ff8_field_finds(int field, std::vector<FieldFind> &out);
bool ff8_draw_point_empty(int id);      // DRAWPOINT's number, 1 on
