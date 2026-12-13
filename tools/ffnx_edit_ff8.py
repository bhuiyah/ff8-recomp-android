"""FF8Recomp: source edits to FFNx's FF8 files for the 64-bit guest boundary, applied by
tools/ffnx_edit_android.py with its FF7 ones (same format: (file, old, new[, 'all'])).

What they fix, by kind:
- pointer truncation: FFNx's FF8 code turns pointers into 32-bit values with uint32_t(p),
  (DWORD)p, reinterpret_cast<uint32_t>(p). On arm64 that cuts a host address. Each becomes
  ffnx_va(p) (src/ffnx_port/include/ffnx_guest.h): a guest pointer passes, a native
  function becomes a guest-callable thunk, anything else stops the run naming the address.
  cmake/ffnx.cmake makes any cast left over a compile error (-Werror=pointer-to-int-cast).
- FFNx data the game reads (code patches point it there): moved into the fixed guest block.
- double pointers a game function fills: guest cells (gptr<T>) instead of host locals.
- game-function pointers kept by FFNx: guest::gfn.
"""

FF8_EDITS = [
    # The FF8 driver table: these slots hold FFNx's functions (ff8_load_driver).
    ('ff8.h',
     '\tgptr<void> field_54;\n\tgptr<void> field_58;\n\tgptr<void> field_5C;\n\tgptr<void> field_60;\n',
     '\tgfn<void(struct texture_set *, struct game_obj *)> field_54;   // FF8Recomp: FFNx functions\n'
     '\tgfn<void(struct texture_set *, struct game_obj *)> field_58;\n'
     '\tgfn<void(struct texture_set *, struct game_obj *)> field_5C;\n'
     '\tgfn<void(struct palette *, struct texture_set *)> field_60;\n'),
    ('ff8.h', '\tgptr<void> field__84;\n\tgptr<void> field_88;\n',
     '\tgfn<void(uint32_t, struct game_obj *)> field__84;   // FF8Recomp: FFNx functions\n'
     '\tgfn<void()> field_88;\n'),

    # ---- ff8_opengl.cpp
    ('ff8_opengl.cpp', 'reinterpret_cast<uint8_t *>(*ff8_externals.effect_struct_27973EC)',
     '(uint8_t *)(*ff8_externals.effect_struct_27973EC).get()'),
    ('ff8_opengl.cpp', 'reinterpret_cast<nvertex *>(graphics_object->field_74)',
     '(nvertex *)graphics_object->field_74.get()'),
    # extended_memory comes from driver_malloc: the guest heap
    ('ff8_opengl.cpp', 'uint32_t(extended_memory)', 'ffnx_va(extended_memory)', 'all'),
    ('ff8_opengl.cpp', 'static int (*ff8_field_key_tests[4])(ff8_field_state_common *);',
     'static guest::gfn<int(ff8_field_state_common *)> ff8_field_key_tests[4];   // FF8Recomp: game functions'),
    ('ff8_opengl.cpp',
     'patch_code_dword(uint32_t(&common_externals.execute_opcode_table[opcodes[i]]), uint32_t(handlers[i]));',
     'patch_code_dword(ffnx_va(&common_externals.execute_opcode_table[opcodes[i]]), ffnx_va(handlers[i]));'),
    ('ff8_opengl.cpp', 'static const double ff8_swirl_half_pixel_double = 0.5;',
     'static const double &ff8_swirl_half_pixel_double = ffnx_guest_static<double>(0.5);   // FF8Recomp: guest block'),
    ('ff8_opengl.cpp', 'static const float ff8_swirl_half_pixel_float = 0.5f;',
     'static const float &ff8_swirl_half_pixel_float = ffnx_guest_static<float>(0.5f);   // FF8Recomp: guest block'),
    ('ff8_opengl.cpp', 'uint32_t(&ff8_swirl_half_pixel_', 'ffnx_va(&ff8_swirl_half_pixel_', 'all'),
    ('ff8_opengl.cpp', 'uint32_t(ff8_main_menu_controller)', 'ffnx_va(ff8_main_menu_controller)'),
    ('ff8_opengl.cpp', 'int(ff8_externals.vibrate_data_summon_quezacotl)',
     'int(ffnx_va(ff8_externals.vibrate_data_summon_quezacotl))', 'all'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x69],',
     'ffnx_va(&common_externals.execute_opcode_table[0x69]),'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x13A],',
     'ffnx_va(&common_externals.execute_opcode_table[0x13A]),'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x0D],',
     'ffnx_va(&common_externals.execute_opcode_table[0x0D]),'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x153],',
     'ffnx_va(&common_externals.execute_opcode_table[0x153]),'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x151],',
     'ffnx_va(&common_externals.execute_opcode_table[0x151]),'),
    ('ff8_opengl.cpp', '(uint32_t)&common_externals.execute_opcode_table[0x0B],',
     'ffnx_va(&common_externals.execute_opcode_table[0x0B]),'),
    ('ff8_opengl.cpp', '(uint32_t)&ff8_externals.cardgame_funcs[4],',
     'ffnx_va(&ff8_externals.cardgame_funcs[4]),'),
    ('ff8_opengl.cpp', 'reinterpret_cast<uint32_t>(+process_battle_effect_scripts)', 'ffnx_va(+process_battle_effect_scripts)'),
    ('ff8_opengl.cpp', 'caller, uint32_t(descriptor), uint32_t(records), stride',
     'caller, ffnx_trace_ptr(descriptor), ffnx_trace_ptr(records), stride'),

    # ---- FFNx's fake DirectDraw objects: the game gets guest COM objects
    # (src/ffnx_port/fake_dd_guest.cpp), and their methods write 4-byte guest cells.
    ('ff8_opengl.cpp', '\tgame_object->dddevice = &_fake_dddevice;\n\tgame_object->front_surface[0] = &_fake_dd_front_surface;\n'
                       '\tgame_object->front_surface[1] = &_fake_dd_back_surface;\n\tgame_object->dd2interface = &_fake_dddevice;\n'
                       '\tgame_object->d3d2device = &_fake_d3d2device;\n',
     '\t// FF8Recomp: guest COM objects (src/ffnx_port/fake_dd_guest.cpp)\n'
     '\tgame_object->dddevice = ffnx_fake_dd_va(&_fake_dddevice);\n\tgame_object->front_surface[0] = ffnx_fake_dd_va(&_fake_dd_front_surface);\n'
     '\tgame_object->front_surface[1] = ffnx_fake_dd_va(&_fake_dd_back_surface);\n\tgame_object->dd2interface = ffnx_fake_dd_va(&_fake_dddevice);\n'
     '\tgame_object->d3d2device = ffnx_fake_dd_va(&_fake_d3d2device);\n'),
    # fake_dd.cpp's own tables are host-only here (the game gets fake_dd_guest.cpp's): their
    # function slots take any function, as MSVC's void * did.
    ('fake_dd.h', '#include <stdint.h>\n',
     '#include <stdint.h>\n\n'
     '// FF8Recomp: a vtable slot of FFNx\'s host-side tables (the game sees src/ffnx_port/fake_dd_guest.cpp\'s)\n'
     'struct fake_fn { void *p = nullptr; fake_fn() = default; fake_fn(int) {} template <class F> fake_fn(F *f) : p((void *)f) {} };\n'),
    ('fake_dd.h', '\tvoid *', '\tfake_fn ', 'all'),
    ('fake_dd.cpp', '\t*dd = &_fake_dddevice;', '\t*(uint32_t *)dd = ffnx_fake_dd_va(&_fake_dddevice);   // FF8Recomp: a 4-byte cell'),
    ('fake_dd.cpp', '\t\t*ppvobj = me;', '\t\t*(uint32_t *)ppvobj = ffnx_va(me);   // FF8Recomp: a 4-byte cell'),
    ('fake_dd.cpp', '\t\t*ppvobj = &_fake_dd_temp_surface;', '\t\t*(uint32_t *)ppvobj = ffnx_fake_dd_va(&_fake_dd_temp_surface);'),
    ('fake_dd.cpp', '\t*clipper = 0;', '\t*(uint32_t *)clipper = 0;   // FF8Recomp: a 4-byte cell'),
    ('fake_dd.cpp', '\t*palette = 0;', '\t*(uint32_t *)palette = 0;   // FF8Recomp: a 4-byte cell'),
    ('fake_dd.cpp', '\t*surface = (LPDIRECTDRAWSURFACE)&_fake_dd_temp_surface;',
     '\t*(uint32_t *)surface = ffnx_fake_dd_va(&_fake_dd_temp_surface);   // FF8Recomp: a 4-byte cell'),

    # The game's CRT FILE (its own fopen/_fsopen): a guest object FFNx only passes along. Not
    # FILE, which the bridge treats as FFNx's host FILE handles (FF7's LGP files).
    ('ff8.h', '\tgfn<FILE *(const char*, const char*, int)> _fsopen;',
     '\tgfn<struct ff8_crt_FILE *(const char*, const char*, int)> _fsopen;   // FF8Recomp: the game\'s CRT FILE'),
    ('ff8_data.cpp', '(FILE *(*)(const char*, const char*, int))get_relative_call(ff8_externals.fopen, 0xA);',
     'decltype(ff8_externals._fsopen)::from_va(get_relative_call(ff8_externals.fopen, 0xA));'),
    ('ff8/file.h', 'FILE *ff8_fopen(const char *fileName, const char *mode);',
     'struct ff8_crt_FILE *ff8_fopen(const char *fileName, const char *mode);   // FF8Recomp: the game\'s CRT FILE'),
    ('ff8/file.cpp', 'FILE *ff8_fopen(const char *fileName, const char *mode)\n',
     'struct ff8_crt_FILE *ff8_fopen(const char *fileName, const char *mode)\n'),
    ('ff8/file.cpp', '\t\tFILE *file = ff8_externals._fsopen(next_direct_file, mode, shflag);',
     '\t\tauto *file = ff8_externals._fsopen(next_direct_file, mode, shflag);'),
    ('ff8/file.cpp', '\tFILE *file = ff8_externals._fsopen(is_redirected ? _filename : fileName, mode, shflag);',
     '\tauto *file = ff8_externals._fsopen(is_redirected ? _filename : fileName, mode, shflag);'),

    # Movie camera data: the game walks it through movie_object->camdata_pointer. 2 MB, too big
    # for the guest block: guest heap, allocated on first use (the guest heap is up by then).
    ('movies.cpp', 'uint8_t ff8_movie_cam_buffer[2*1024*1024]; // 2MB',
     '// FF8Recomp: the game reads the camera data itself: guest heap, allocated on first use\n'
     'static uint8_t (*ff8_movie_cam_buffer_get())[2*1024*1024] {\n'
     '\tauto *&p = reinterpret_cast<uint8_t (*&)[2*1024*1024]>(ffnx_kept[FFNX_KEPT_MOVIE_CAM]);   // kept with save states (ffnx_guest.h)\n'
     '\tif (!p) p = (uint8_t (*)[2*1024*1024])guest_calloc(1, 2*1024*1024);\n'
     '\tif (!p) guest::fatal("ff8_movie_cam_buffer: guest heap exhausted", 2*1024*1024);\n'
     '\treturn p;\n'
     '}\n'
     '#define ff8_movie_cam_buffer (*ff8_movie_cam_buffer_get())'),

    # Arrays handed to a game function (load_field_models reads FIELD_VRAM_POS_LENGTH entries):
    # the bridge's bounce copies one struct for a host pointer, so they live in guest memory.
    ('ff8/vram.cpp', '\tVramPos tex_vram_pos[FIELD_VRAM_POS_LENGTH] = {}, pal_vram_pos[FIELD_VRAM_POS_LENGTH] = {};',
     '\t// FF8Recomp: guest memory (the game reads the whole arrays), cleared for each call\n'
     '\tauto *&ff8r_vram_pos_arrays = reinterpret_cast<VramPos *&>(ffnx_kept[FFNX_KEPT_VRAM_POS]);   // kept with save states (ffnx_guest.h)\n'
     '\tif (!ff8r_vram_pos_arrays) ff8r_vram_pos_arrays = (VramPos *)guest_calloc(2 * FIELD_VRAM_POS_LENGTH, sizeof(VramPos));\n'
     '\tif (!ff8r_vram_pos_arrays) guest::fatal("ff8_field_open_chara_one: guest heap exhausted", 0);\n'
     '\tVramPos *tex_vram_pos = ff8r_vram_pos_arrays, *pal_vram_pos = ff8r_vram_pos_arrays + FIELD_VRAM_POS_LENGTH;\n'
     '\tmemset(ff8r_vram_pos_arrays, 0, 2 * FIELD_VRAM_POS_LENGTH * sizeof(VramPos));'),

    # Save states (GitHub #20): a load replaces the whole game heap, so a block FFNx keeps a host
    # pointer to across frames must not be there, or its writes and frees land in the restored
    # game. The texture reload fix's copies of image data (written and freed inside the game's
    # texture page reload, sub_4653B0) and texture mods' decoded images are FFNx's own: host memory.
    ('ff8_opengl.cpp', '\t\tdriver_free(reload_buffer[reload_buffer_index].image_data);\n',
     '\t\tfree(reload_buffer[reload_buffer_index].image_data);   // FF8Recomp: host memory (save states)\n'),
    ('ff8_opengl.cpp', '\t\treload_buffer[reload_buffer_index].image_data = (char*)driver_malloc(size);\n',
     '\t\treload_buffer[reload_buffer_index].image_data = (char*)malloc(size);   // FF8Recomp: host memory (save states)\n'),
    ('ff8/texture_packer.cpp', '\t\tuint32_t *imageData = (uint32_t*)driver_malloc(newTexture.pixelW() * newTexture.h() * 4);\n',
     '\t\tuint32_t *imageData = (uint32_t*)malloc(newTexture.pixelW() * newTexture.h() * 4);   // FF8Recomp: host memory (save states)\n'),
    ('ff8/texture_packer.cpp', '\t\t\tdriver_free(imageData);\n',
     '\t\t\tfree(imageData);\n'),
    ('ff8/mod.cpp', '\t\tdriver_free(_image);\n',
     '\t\tfree(_image);   // FF8Recomp: host memory (texture_packer.cpp)\n'),
    # The battle swirl's last framebuffer texture is the game's (a tex_header): it travels with
    # the state, so the next swirl destroys the restored game's one, not another heap's.
    ('ff8_opengl.cpp', '\tstatic struct tex_header *last_tex_header = 0;\n',
     '\tauto *&last_tex_header = reinterpret_cast<struct tex_header *&>(ffnx_kept[FFNX_KEPT_SWIRL_TEX]);   // FF8Recomp: kept with save states\n'),

    # FFNx tables the game reads through FFNx's patches: in the fixed guest block
    ('ff8/battle/ai.cpp', 'static uint8_t ff8_ai_index_table[FF8_AI_INDEX_TABLE_SIZE];',
     'static uint8_t (&ff8_ai_index_table)[FF8_AI_INDEX_TABLE_SIZE] = ffnx_guest_static_zero<uint8_t, FF8_AI_INDEX_TABLE_SIZE>();   // FF8Recomp: guest block'),
    ('ff8/battle/ai.cpp', 'static uint32_t ff8_ai_jump_table[FF8_AI_JUMP_TABLE_SIZE];',
     'static uint32_t (&ff8_ai_jump_table)[FF8_AI_JUMP_TABLE_SIZE] = ffnx_guest_static_zero<uint32_t, FF8_AI_JUMP_TABLE_SIZE>();   // FF8Recomp: guest block'),
    ('ff8/fonts.cpp', 'uint8_t font_character_width_local_field[452];',
     'uint8_t (&font_character_width_local_field)[452] = ffnx_guest_static_zero<uint8_t, 452>();   // FF8Recomp: guest block'),

    # the game's CRT _open(path, flags, ...) is cdecl: a fixed 3-argument thunk reads the
    # optional mode (an extra stack word is harmless; the caller pops)
    ('ff8_opengl.cpp', 'replace_function(ff8_externals._open, ff8_open);',
     'replace_function(ff8_externals._open, +[](const char *path, int oflag, int pmode) -> int { return ff8_open(path, oflag, pmode); });   // FF8Recomp'),

    # FF7's per-frame step (quickboot, the second screen, stepped code values) runs from FF7's
    # frame limiter; FF8's runs here, once a frame
    ('common.cpp', '\n\tframe_counter++;\n\n',
     '\n\tframe_counter++;\n\tif (ff8) ffnx_recomp_step_code_c();   // FF8Recomp: src/ffnx_port/patch_recomp.cpp\n\n'),
    ('common.cpp', 'char basedir[BASEDIR_LENGTH];\n',
     'char basedir[BASEDIR_LENGTH];\n'
     'extern "C" void ffnx_recomp_step_code_c();   // FF8Recomp: per-frame step (src/ffnx_port/patch_recomp.cpp)\n'),

    # ---- user data (FF8's saves, ff8input.cfg, temp files; Steam's save metadata): on Windows
    # Documents\Square Enix\FINAL FANTASY VIII Steam\user_<steam id>. Here the game folder's
    # save/ (save/user_0 for save files, the same shape); src/hle/ff8_af3dn.c hands these host
    # paths back to the game as C:\FF8\... paths.
    ('common.cpp', 'void get_userdata_path(PCHAR buffer, size_t bufSize, bool isSavegameFile)\n{\n\tPWSTR outPath = NULL;\n',
     'void get_userdata_path(PCHAR buffer, size_t bufSize, bool isSavegameFile)\n{\n'
     '#ifdef FFNX_ANDROID\n'
     '\t// FF8Recomp: <game folder>/save, and save/user_0 for save files\n'
     '\tif (!getcwd(buffer, bufSize)) buffer[0] = 0;\n'
     '\tstrncat(buffer, isSavegameFile ? "/save/user_0" : "/save", bufSize - strlen(buffer) - 1);\n'
     '\t{ std::error_code ec; std::filesystem::create_directories(buffer, ec); }\n'
     '\treturn;\n'
     '#endif\n'
     '\tPWSTR outPath = NULL;\n'),
    ('metadata.cpp', "    userID.assign(strrchr(userPath, '_') + 1);",
     "    const char *user_sep = strrchr(userPath, '_');   // FF8Recomp: no user_<id> folder means id 0\n"
     "    userID.assign(user_sep ? user_sep + 1 : \"0\");"),

    # ---- ff8_data.cpp: the zoom function's own type (guest cells for its double pointers)
    ('ff8_data.cpp',
     'ff8_externals.world_calc_zoom_sub_50F900 = guest::gfn<int16_t(int16_t *, int16_t **, uint32_t **)>::from_va(',
     'ff8_externals.world_calc_zoom_sub_50F900 = decltype(ff8_externals.world_calc_zoom_sub_50F900)::from_va('),

    # ---- battle/effect_camera.cpp
    ('ff8/battle/effect_camera.cpp', 'uint32_t(_ReturnAddress())', 'guest::caller_va()'),
    ('ff8/battle/effect_camera.cpp', 'static ff8_magic_effect_init effect_camera_original_init = nullptr;',
     'static guest::gfn<int(ff8_battle_magic_cast_context *)> effect_camera_original_init;   // FF8Recomp: a game function'),
    ('ff8/battle/effect_camera.cpp', '\tff8_magic_effect_init init = effect_camera_original_init;',
     '\tauto init = effect_camera_original_init;'),
    ('ff8/battle/effect_camera.cpp',
     'static void *ff8_effect_camera_read_effect(int effect_id, ff8_magic_effect_init *init)',
     'static void *ff8_effect_camera_read_effect(int effect_id, uint32_t *init)   // FF8Recomp: a guest cell holding a game function'),
    ('ff8/battle/effect_camera.cpp', 'guest::gfn<void *(int, ff8_magic_effect_init *)>',
     'guest::gfn<void *(int, uint32_t *)>'),
    ('ff8/battle/effect_camera.cpp',
     '\tif (*init != nullptr)\n\t{\n\t\teffect_camera_original_init = *init;',
     '\tif (*init != 0)\n\t{\n\t\teffect_camera_original_init = guest::gfn<int(ff8_battle_magic_cast_context *)>::from_va(*init);'),
    ('ff8/battle/effect_camera.cpp', '\t\t*init = ff8_effect_camera_effect_start;',
     '\t\t*init = ffnx_va(ff8_effect_camera_effect_start);'),

    # ---- battle/stage.cpp: compares two pointers into the same buffer
    ('ff8/battle/stage.cpp', 'uint32_t(pos_next_model) > uint32_t(after_vertices)', 'pos_next_model > after_vertices'),

    # ---- esc_menu.cpp: the ordering table and sprites the game's draw calls link together
    ('ff8/esc_menu.cpp', 'static uint32_t ot = 0;',
     'static uint32_t &ot = ffnx_guest_static<uint32_t>(0u);   // FF8Recomp: guest block'),
    ('ff8/esc_menu.cpp', 'static ff8_draw_menu_sprite_texture_infos sprites[256];',
     'static ff8_draw_menu_sprite_texture_infos (&sprites)[256] = ffnx_guest_static_zero<ff8_draw_menu_sprite_texture_infos, 256>();   // FF8Recomp: guest block'),
    ('ff8/esc_menu.cpp', 'draw_menu(int(&ot),', 'draw_menu(int(ffnx_va(&ot)),'),

    # ---- fonts.cpp
    ('ff8/fonts.cpp', 'memcpy_code(uint32_t(font_alignment_data),', 'memcpy_code(ffnx_va(font_alignment_data),'),
    ('ff8/fonts.cpp', 'memcpy_code(uint32_t(font_character_width_local_field),',
     'memcpy_code(ffnx_va(font_character_width_local_field),'),
    ('ff8/fonts.cpp', 'texture_infos = ff8_draw_icon_or_key1(\n                int(a1),',
     'texture_infos = ff8_draw_icon_or_key1(\n                int(ffnx_va(a1)),'),
    ('ff8/fonts.cpp', 'ff8_draw_icon_or_key1(int(a1), a2', 'ff8_draw_icon_or_key1(int(ffnx_va(a1)), a2'),
    ('ff8/fonts.cpp', 'void *buffer2 = nullptr;', 'gptr<int> buffer2 = nullptr;   // FF8Recomp: a guest cell the game fills', 'all'),
    ('ff8/fonts.cpp', '(int **)&buffer2', '&buffer2 /* FF8Recomp: guest cell */', 'all'),
    ('ff8/fonts.cpp', 'replace_function(reinterpret_cast<uint32_t>(ff8_externals.get_character_width),',
     'replace_function(ffnx_va(ff8_externals.get_character_width),'),
    # the game function writes a 32-bit count (size_t on x86)
    ('ff8/fonts.cpp', '    size_t element_count;', '    uint32_t element_count;   // FF8Recomp: 4 bytes, size_t on x86'),

    # ---- texture_packer.cpp: tells a small id from a name pointer
    ('ff8/texture_packer.cpp', 'if ((uint32_t)textureName > 32)', 'if ((uintptr_t)textureName > 32)'),

    # ---- mod.cpp: a texture drawn at a larger scale that is not a multiple of its own (two mod
    # textures of different sizes on one page, 2x next to 3x): the ratio was cut to a whole number,
    # so each pixel block read past its source, the last one past the end of the image (#8)
    ('ff8/mod.cpp', '\tconst uint8_t scaleRatio = targetScale / sourceScale;\n',
     '\t// FF8Recomp: targetScale need not be a multiple of sourceScale\n'),
    ('ff8/mod.cpp',
     '*(sourceRgbaCur + xPix / scaleRatio + yPix / scaleRatio * sourceRgbaW),',
     '*(sourceRgbaCur + xPix * sourceScale / targetScale + yPix * sourceScale / targetScale * sourceRgbaW),   // FF8Recomp: stays inside the source'),

    # ---- uv_patch.cpp: the world map's polygon condition, a game function pointer in game memory
    ('ff8/uv_patch.cpp',
     '\t*(void **)ff8_externals.worldmap_polygon_condition_2045C8C = current_polygon_condition_old;',
     '\t*(uint32_t *)ff8_externals.worldmap_polygon_condition_2045C8C = (uint32_t)(uintptr_t)current_polygon_condition_old;   // FF8Recomp: a 4-byte cell'),
    ('ff8/uv_patch.cpp', '::from_va((uint32_t)(current_polygon_condition_old))',
     '::from_va((uint32_t)(uintptr_t)(current_polygon_condition_old))'),
    ('ff8/uv_patch.cpp',
     '\tvoid **current_polygon_condition_dword_2045964 = (void **)ff8_externals.worldmap_polygon_condition_2045C8C;',
     '\tuint32_t *current_polygon_condition_dword_2045964 = (uint32_t *)ff8_externals.worldmap_polygon_condition_2045C8C;   // FF8Recomp: a 4-byte cell'),
    ('ff8/uv_patch.cpp', '\t\tcurrent_polygon_condition_old = *current_polygon_condition_dword_2045964;',
     '\t\tcurrent_polygon_condition_old = (void *)(uintptr_t)*current_polygon_condition_dword_2045964;'),
    ('ff8/uv_patch.cpp', '\t\t*current_polygon_condition_dword_2045964 = current_polygon_condition;',
     '\t\t*current_polygon_condition_dword_2045964 = ffnx_va(current_polygon_condition);'),
    ('ff8/uv_patch.cpp', 'ff8_externals.ssigpu_callbacks_1[52] = uint32_t(ssigpu_callback_sub_461E00);',
     'ff8_externals.ssigpu_callbacks_1[52] = ffnx_va(ssigpu_callback_sub_461E00);'),

    # ---- vram.cpp
    # A field's new-style background is only looked for when its folder exists, and a mod's folder is
    # not on disk under mods/Textures (AxlRose's WIP: 303 backgrounds never loaded, #13). Only here, not
    # in stat(): FFNx lists other folders it finds (hext/) with std::filesystem.
    ('ff8/vram.cpp', 'uint32_t ff8_field_read_map_data(char *filename, uint8_t *map_data)\n{\n',
     'extern "C" int ff7_mods_has_dir(const char *rel);   // FF8Recomp: src/mods/mods.cpp\n\n'
     'uint32_t ff8_field_read_map_data(char *filename, uint8_t *map_data)\n{\n'),
    ('ff8/vram.cpp', '\tbool has_dir = dirExists(tex_abs_directory);\n',
     '\tbool has_dir = dirExists(tex_abs_directory)\n'
     '\t\t|| ff7_mods_has_dir((mod_path + "/" + tex_directory).c_str());   // FF8Recomp: a mod has the folder\n'),
    ('ff8/vram.cpp', 'effect_id, uint32_t(data), ret);', 'effect_id, ffnx_trace_ptr(data), ret);'),
    ('ff8/vram.cpp', '\t\t\t\tuint32_t(data));', '\t\t\t\tffnx_trace_ptr(data));'),
    ('ff8/vram.cpp', 'int(target)', 'int(ffnx_trace_ptr(target))', 'all'),
    ('ff8/vram.cpp', 'int(vram_palette)', 'int(ffnx_trace_ptr(vram_palette))', 'all'),
    ('ff8/vram.cpp', 'DWORD(texture_data)', 'ffnx_va(texture_data)', 'all'),
    ('ff8/vram.cpp', 'current_tex_page->sub_tri_gfxobj == nullptr ? current_tex_page->sub_tex_header : ',
     'current_tex_page->sub_tri_gfxobj == nullptr ? (ff8_tex_header *)current_tex_page->sub_tex_header : '),

    # ---- widescreen.cpp
    ('ff8/widescreen.cpp',
     'int16_t ff8_battle_world_calc_zoom(int16_t *descriptor, int16_t **vertices, uint32_t **projected_vertices)',
     'int16_t ff8_battle_world_calc_zoom(int16_t *descriptor, gptr<int16_t> *vertices, gptr<uint32_t> *projected_vertices)   // FF8Recomp: guest cells'),
    ('ff8/widescreen.cpp', 'static int (*ff8_worldmap_model_store_depths)(uint32_t *, uint32_t *, uint32_t *);',
     'static guest::gfn<int(uint32_t *, uint32_t *, uint32_t *)> ff8_worldmap_model_store_depths;   // FF8Recomp: a game function'),
    ('ff8/widescreen.cpp', 'reinterpret_cast<uint32_t>(', 'ffnx_va(', 'all'),
    # the shop's panels, 16:9 only: the host jumped to the game's addresses (#19)
    ('ff8/widescreen.cpp', 'using ff8_shop_draw_panel = int (*)(int, int *, int, int, int);',
     'using ff8_shop_draw_panel = guest::gfn<int(int, int *, int, int, int)>;   // FF8Recomp: game functions'),
    ('ff8/widescreen.cpp', 'reinterpret_cast<ff8_shop_draw_panel>(', 'ff8_shop_draw_panel::from_va(', 'all'),

    # ---- world/wmset.cpp: size_t is 64-bit here
    ('ff8/world/wmset.cpp', 'max = std::min(max, pos / 4);', 'max = std::min<size_t>(max, pos / 4);', 'all'),
    ('ff8/world/wmset.cpp', 'max2 = std::min(max2, frame_pos / 4);', 'max2 = std::min<size_t>(max2, frame_pos / 4);'),

    # ---- voice.cpp (FF8 battle parts; the file is shared with FF7, so outside
    # rewrite_ff8_pointer_reads): pointers read out of game memory are 4-byte guest cells.
    # ff8_battle_get_monster_name replaces sub_495100 and runs as soon as a battle opens.
    ('voice.cpp', 'char* ret = *((char**)*(ff8_externals.battle_char_struct_dword_1D27B10 + 0x34 * idx));',
     'char* ret = guest::ptr_of<char>(*(uint32_t *)ff8_externals.battle_char_struct_dword_1D27B10[0x34 * idx].get());   // FF8Recomp: guest cell'),
    ('voice.cpp', 'const byte *action = *(const byte **)(task + 4);',
     'const byte *action = guest::ptr_of<const byte>(*(uint32_t *)(task + 4));   // FF8Recomp: guest cell'),
    ('voice.cpp', 'ff8_decode_text(*(const char **)(task + 4))',
     'ff8_decode_text(guest::ptr_of<const char>(*(uint32_t *)(task + 4)))'),

    # ---- game addresses cast to native function types (auto x = (R *(*)(...))addr): the
    # host would jump to the guest address. Guest calls instead.
    ('ff8/vram.cpp',
     'auto open_effect = (void *(*)(const char*,void*,int,DWORD*))ff8_externals.load_magic_data_sub_571900;',
     'auto open_effect = guest::gfn<void *(const char*,void*,int,DWORD*)>::from_va(ff8_externals.load_magic_data_sub_571900);   // FF8Recomp: a game function'),
    ('ff8/esc_menu.cpp',
     'auto draw_icon = (ff8_draw_menu_sprite_texture_infos *(*)(int, ff8_draw_menu_sprite_texture_infos *, int, uint16_t, uint16_t, int))ff8_externals.ff8_draw_icon_or_key1;',
     'auto draw_icon = guest::gfn<ff8_draw_menu_sprite_texture_infos *(int, ff8_draw_menu_sprite_texture_infos *, int, uint16_t, uint16_t, int)>::from_va(ff8_externals.ff8_draw_icon_or_key1);   // FF8Recomp: a game function'),

    ('ff8/battle/anim_set.cpp',
     'typedef void *(*ff8_set_com_file_data)(void *anim_header, ff8_battle_com_file_data *com_file_data, int sections);',
     'typedef guest::gfn<void *(void *anim_header, ff8_battle_com_file_data *com_file_data, int sections)> ff8_set_com_file_data;   // FF8Recomp: a game function'),
    ('ff8/battle/anim_set.cpp',
     'ff8_set_com_file_data set_com_file_data = (ff8_set_com_file_data)ff8_externals.battle_set_com_file_data_sub_502270;',
     'ff8_set_com_file_data set_com_file_data = ff8_set_com_file_data::from_va(ff8_externals.battle_set_com_file_data_sub_502270);'),

    # ---- game pointer tables read as T ** (8-byte cells): 4-byte guest cells
    ('ff8/fonts.cpp',
     '    uint8_t **dword_1D76608 = (uint8_t **)ff8_externals.dword_1D76608;\n    uint8_t *output = *dword_1D76608;',
     '    uint32_t *dword_1D76608 = (uint32_t *)ff8_externals.dword_1D76608;   // FF8Recomp: a guest cell\n'
     '    uint8_t *output = guest::ptr_of<uint8_t>(*dword_1D76608);'),
    ('ff8/vram.cpp',
     '\tuint32_t **chara_one_model_data = (uint32_t **)ff8_externals.dword_24FEE48;\n\tuint32_t *model_data = chara_one_model_data[model_id_2];',
     '\tuint32_t *chara_one_model_data = (uint32_t *)ff8_externals.dword_24FEE48;   // FF8Recomp: guest cells\n'
     '\tuint32_t *model_data = guest::ptr_of<uint32_t>(chara_one_model_data[model_id_2]);'),

    # ---- music: Android has no DirectMusic. The 2013 release's music goes through FFNx's own
    # audio engine (use_external_music, as for the Remastered), which finds the game's own
    # segments and streams by name and plays segments with src/ffnx_port/dmusic (FF8.dls).
    ('common.cpp',
     '\t\t\t\t// Steam edition contains movies unpacked\n\t\t\t\tenable_ffmpeg_videos = true;\n\n\t\t\t\t// Eyes on me patch\n',
     '\t\t\t\t// Steam edition contains movies unpacked\n\t\t\t\tenable_ffmpeg_videos = true;\n\n'
     '\t\t\t\t// FF8Recomp: no DirectMusic on Android: FFNx plays the music (src/ffnx_port/dmusic)\n'
     '\t\t\t\tuse_external_music = true;\n\n\t\t\t\t// Eyes on me patch\n'),
    ('audio.cpp', '\t\tif (fileExists(_out)) {\n\t\t\treturn true;\n\t\t}\n\t}\n',
     '\t\tif (fileExists(_out)) {\n\t\t\treturn true;\n\t\t}\n\t}\n\n'
     '\t// FF8Recomp: external_music_path is Junction VIII\'s data/music (GameInstall.java, #17); FFNx\'s own folder after it\n'
     '\tif (ff8 && _type == NxAudioEngineLayer::NXAUDIOENGINE_MUSIC)\n'
     '\t\tfor (const std::string &extension: extensions) {\n'
     '\t\t\tsnprintf(_out, MAX_PATH, "%s/data/music/dmusic/ogg/%s.%s", basedir, _key, extension.c_str());\n'
     '\t\t\tif (fileExists(_out)) return true;\n'
     '\t\t}\n\n'
     '\t// FF8Recomp: the 2013 release\'s own music files by name (src/ffnx_port/dmusic/sgt_source.cpp)\n'
     '\tif (ff8 && !ff8_remastered_edition && _type == NxAudioEngineLayer::NXAUDIOENGINE_MUSIC && ffnx_ff8_music_file(_out, MAX_PATH, _key)) return true;\n'),
    ('audio.cpp', '\t\tif (_openpsf_loaded && SoLoud::OpenPsf::is_our_path(filename)) {',
     '\t\tif (ff8) music = ffnx_ff8_load_segment(filename);   // FF8Recomp: DirectMusic segments (src/ffnx_port/dmusic)\n\n'
     '\t\tif (music == nullptr && _openpsf_loaded && SoLoud::OpenPsf::is_our_path(filename)) {'),
    ('audio.cpp', '\nNxAudioEngine nxAudioEngine;\n',
     '\n// FF8Recomp: src/ffnx_port/dmusic/sgt_source.cpp\n'
     'extern "C" bool ffnx_ff8_music_file(char *out, size_t out_size, const char *key);\n'
     'SoLoud::AudioSource *ffnx_ff8_load_segment(const char *path);\n\n'
     'NxAudioEngine nxAudioEngine;\n'),

    # ---- remaster.cpp: FFNx's mode for the 2000 exe with the Remastered's assets (main.zzz,
    # other.zzz; FFVIII.exe beside them). The game's app_path is the guest's (C:\FF8): the
    # archives are opened at FFNx's host game folder. The model pointer comes as a guest cell.
    ('ff8/remaster.cpp', 'snprintf(fullpath, sizeof(fullpath), "%s/main.zzz", ff8_externals.app_path);',
     'snprintf(fullpath, sizeof(fullpath), "%s/main.zzz", basedir);   // FF8Recomp: the host game folder'),
    ('ff8/remaster.cpp', 'snprintf(fullpath, sizeof(fullpath), "%s/other.zzz", ff8_externals.app_path);',
     'snprintf(fullpath, sizeof(fullpath), "%s/other.zzz", basedir);'),
    ('ff8/remaster.cpp', 'void field_sub_530C30(int a1, int a2, int **a3)\n{\n    next_field_model_divisor = get_model_divisor(uint32_t(*a3));',
     'void field_sub_530C30(int a1, int a2, gptr<int> *a3)   // FF8Recomp: a guest cell\n{\n    next_field_model_divisor = get_model_divisor(*(uint32_t *)a3);'),

    # ---- exe_data.cpp: the same, for the card-name table (ff8_get_card_name replaces a game
    # function) and the draw-point messages
    ('exe_data.cpp', '*(uint8_t **)ff8_externals.card_name_positions',
     'guest::ptr_of<uint8_t>(*(uint32_t *)(uintptr_t)ff8_externals.card_name_positions)', 'all'),
    ('exe_data.cpp', '*(uint16_t **)ff8_externals.card_name_positions',
     'guest::ptr_of<uint16_t>(*(uint32_t *)(uintptr_t)ff8_externals.card_name_positions)', 'all'),
    ('exe_data.cpp', '*(char **)ff8_externals.card_name_positions',
     'guest::ptr_of<char>(*(uint32_t *)(uintptr_t)ff8_externals.card_name_positions)', 'all'),

    # ---- zzz_archive: the Remastered's archive files go to the game as file descriptors (its
    # _read/_lseek/_close are FFNx's, keyed by them). On Windows they come from FFNx's own CRT,
    # small numbers like the game's; some game code takes any descriptor as an index into a
    # 20-entry table of its own (the world map's file layer, 0x51BF50 at 0xB8D480) and only
    # small ones are harmless there. Android's host descriptors are large (59): that read the
    # strings after the table and freed "file". The game gets a small number, counted down
    # from 19: inside that table, and away from the game's own CRT descriptors (counted up
    # from 3; FFNx's hooks take a number in its archive map first). The host descriptor stays
    # inside for the reads.
    ('ff8/zzz_archive.h', '\t\tinline int fd() const {\n\t\t\treturn _fd;\n\t\t}',
     '\t\tinline int fd() const {\n\t\t\treturn _gameFd;   // FF8Recomp: a small number for the game (zzz_archive.cpp)\n\t\t}'),
    ('ff8/zzz_archive.h', '\t\tint _fd;\n\t\tint64_t _pos;',
     '\t\tint _fd;\n\t\tint _gameFd;\n\t\tint64_t _pos;'),
    ('ff8/zzz_archive.cpp', 'Zzz::File::File(const ZzzTocEntry &tocEntry, int fd) :\n\t_tocEntry(tocEntry), _fd(fd), _pos(tocEntry.filePos)\n{\n}',
     '// FF8Recomp: the numbers handed to the game, the highest free from 19 down (zzz_archive.h)\n'
     'static bool zzz_game_fds[20];\n'
     'static int zzz_game_fd_take()\n{\n\tfor (int i = 19; i >= 10; --i) if (!zzz_game_fds[i]) { zzz_game_fds[i] = true; return i; }\n'
     '\tffnx_error("Zzz: more than 10 archive files open at once\\n");\n\treturn -1;\n}\n\n'
     'Zzz::File::File(const ZzzTocEntry &tocEntry, int fd) :\n\t_tocEntry(tocEntry), _fd(fd), _gameFd(zzz_game_fd_take()), _pos(tocEntry.filePos)\n{\n}'),
    ('ff8/zzz_archive.cpp', '\tif (trace_all) ffnx_trace("Zzz::File::close: %s\\n", _tocEntry.fileName);\n\n\t_close(_fd);',
     '\tif (trace_all) ffnx_trace("Zzz::File::close: %s\\n", _tocEntry.fileName);\n\n\t_close(_fd);\n\tif (_gameFd >= 10 && _gameFd < 20) zzz_game_fds[_gameFd] = false;'),
    ('exe_data.cpp', '*(uint8_t **)ff8_externals.drawpoint_messages',
     'guest::ptr_of<uint8_t>(*(uint32_t *)(uintptr_t)ff8_externals.drawpoint_messages)', 'all'),

    # The Remastered's program has no call at WinMain+0x23: Dotemu's patch NOPs the call to
    # manage_time_engine and calls enable_rdtsc(1) itself at WinMain+0xF. FFNx followed the NOPs
    # to a junk "function" (0x90E72A62) and read enable_rdtsc at junk+0x21: harmless where that
    # address happens to be mapped (the Thor), a fault in DllMain where it is not (GitHub #4, a
    # Galaxy Z Fold6). Take enable_rdtsc from the Remastered's own call and hook no time engine.
    ('ff8_data.cpp',
     '\tff8_externals.manage_time_engine_sub_569971 = get_relative_call(common_externals.winmain, 0x23);\n'
     '\tff8_externals.enable_rdtsc_sub_40AA00 = (int (*)(int))get_relative_call(ff8_externals.manage_time_engine_sub_569971, 0x21);\n',
     '\tif (*(uint8_t *)(uintptr_t)(common_externals.winmain + 0x23) == 0xE8)   // FF8Recomp: not the Remastered (GitHub #4)\n'
     '\t{\n'
     '\t\tff8_externals.manage_time_engine_sub_569971 = get_relative_call(common_externals.winmain, 0x23);\n'
     '\t\tff8_externals.enable_rdtsc_sub_40AA00 = (int (*)(int))get_relative_call(ff8_externals.manage_time_engine_sub_569971, 0x21);\n'
     '\t}\n'
     '\telse\n'
     '\t{\n'
     '\t\tff8_externals.manage_time_engine_sub_569971 = 0;   // NOPped: push 1; call enable_rdtsc at WinMain+0xF\n'
     '\t\tff8_externals.enable_rdtsc_sub_40AA00 = (int (*)(int))get_relative_call(common_externals.winmain, 0xF);\n'
     '\t}\n'),
    ('common.cpp',
     '\t\t\treplace_function(ff8_externals.manage_time_engine_sub_569971, ff8_manage_time_engine);\n',
     '\t\t\tif (ff8_externals.manage_time_engine_sub_569971)   // FF8Recomp: none on the Remastered (ff8_data.cpp)\n'
     '\t\t\t\treplace_function(ff8_externals.manage_time_engine_sub_569971, ff8_manage_time_engine);\n'),
    # The game's memory from 0x1F9DC40 up lives ff8_tail_delta higher (GitHub #2, #27, src/host/ff8_tail.c):
    # the addresses FFNx has in it as numbers.
    ('ff8_opengl.cpp',
     '\tfor (const auto &patch : patches)\n\t{\n\t\tconst bool valid =',
     '\tfor (auto patch : patches)\n\t{\n\t\textern uint32_t ff8_tail_delta;   // FF8Recomp: src/host/ff8_tail.c (#27)\n\t\tif (patch.classic_offset >= 0x1F9DC40 && patch.classic_offset < 0x279F000) patch.classic_offset += ff8_tail_delta;   // FF8Recomp\n\t\tconst bool valid ='),
    ('overlay.cpp', '(void*)0x401000, 0x27A0000 - 0x401000, 0x401000);', '(void*)0x401000, 0x1F9E000 - 0x401000, 0x401000);   // FF8Recomp: the rest has moved (GitHub #2)'),
    # The Remastered's enemies have more vertices than the original's: FFNx moves the buffer each
    # "breaks apart" effect copies the enemy into, in five of the game's six copies of it. This is
    # the sixth: the copy ran over the effect's task lists, and the battle crashed.
    ('ff8_opengl.cpp',
     '\t\t{ 0x81F4E9, 0x262B1E8, 0x400000, ff8_battle_effect_layout_patch_mode::effect_arena },\n',
     '\t\t{ 0x81F4E9, 0x262B1E8, 0x400000, ff8_battle_effect_layout_patch_mode::effect_arena },\n'
     '\t\t{ 0x821263, 0x263DA20, 0x400000, ff8_battle_effect_layout_patch_mode::effect_arena },   // FF8Recomp\n'),
    # Mods replace what is inside the Remastered's archives: a mod folder laid out as Demaster unpacks
    # them (data/lang-en/battle.fs, data/field.fs, textures/battle.fs/hd_new/..., with or without
    # DEMASTER_EXP/ above) is read instead (FFVIII Crystal's Remastered version and others).
    ('ff8/zzz_archive.cpp',
     'bool Zzz::lookup(const char *fileName, ZzzTocEntry *tocEntry) const\n{\n',
     '// FF8Recomp: src/ffnx_port/demaster.cpp, src/mods/mods.cpp\n'
     'extern "C" const char *ff8_demaster_dds(const char *archived, char *buf, unsigned n);\n'
     'extern "C" const char *ff7_mods_redirect(const char *rel, char *buf, unsigned n);\n'
     'static const char *zzz_mod_file(const char *fileName, char *buf, unsigned n)\n{\n'
     '\tchar rel[ZZZ_FILENAME_MAX_SIZE + 16] = "demaster_exp/";\n\tchar *name = rel + 13;\n\tint i = 0;\n'
     '\tfor (; fileName[i] != 0 && i < ZZZ_FILENAME_MAX_SIZE - 1; ++i) name[i] = fileName[i] == \'\\\\\' ? \'/\' : tolower(fileName[i]);\n'
     '\tname[i] = 0;\n'
     '\tif (const char *path = ff7_mods_redirect(name, buf, n)) return path;\n'
     '\treturn ff7_mods_redirect(rel, buf, n);\n}\n\n'
     'bool Zzz::lookup(const char *fileName, ZzzTocEntry *tocEntry) const\n{\n'),
    ('ff8/zzz_archive.cpp',
     '\tif (it == _toc.end()) {\n\t\tif (trace_all || trace_files) ffnx_error("Zzz::%s: file %s not found in %s\\n"',
     '\tif (it == _toc.end()) {\n\t\tchar modFile[MAX_PATH * 4];   // FF8Recomp: a file only a mod has\n'
     '\t\tif (tocEntry == nullptr && (zzz_mod_file(fileName, modFile, sizeof(modFile)) != nullptr\n'
     '\t\t\t|| ff8_demaster_dds(fileName, modFile, sizeof(modFile)) != nullptr)) return true;\n\n'
     '\t\tif (trace_all || trace_files) ffnx_error("Zzz::%s: file %s not found in %s\\n"'),
    ('ff8/zzz_archive.cpp',
     '\terrno_t err = _sopen_s(&fd, _fileName, _O_BINARY, _SH_DENYNO, _S_IREAD);\n\tif (err != 0)\n\t{\n\t\treturn nullptr;\n\t}\n\n\tZzzTocEntry tocEntry;\n',
     '\tchar modFile[MAX_PATH * 4];   // FF8Recomp: a mod has this file\n'
     '\tif (zzz_mod_file(fileName, modFile, sizeof(modFile)) != nullptr && _sopen_s(&fd, modFile, _O_BINARY, _SH_DENYNO, _S_IREAD) == 0)\n\t{\n'
     '\t\tZzzTocEntry modEntry = {};\n'
     '\t\tconst int64_t size = _lseeki64(fd, 0, SEEK_END);\n'
     '\t\tif (size >= 0 && size <= 0xFFFFFFFFll && _lseeki64(fd, 0, SEEK_SET) == 0)\n\t\t{\n'
     '\t\t\tmodEntry.fileSize = uint32_t(size);\n'
     '\t\t\ttoWindowsSeparators(fileName, modEntry.fileName);\n'
     '\t\t\tmodEntry.fileNameSize = uint32_t(strlen(modEntry.fileName));\n'
     '\t\t\treturn new File(modEntry, fd);\n\t\t}\n\t\t_close(fd);\n\t}\n\n'
     '\terrno_t err = _sopen_s(&fd, _fileName, _O_BINARY, _SH_DENYNO, _S_IREAD);\n\tif (err != 0)\n\t{\n\t\treturn nullptr;\n\t}\n\n\tZzzTocEntry tocEntry;\n'),
    # Demaster mods (src/ffnx_port/demaster.cpp): the page of a texture is kept with its name, a .dds of
    # a mod's goes before the archive's .png, and a whole page comes from the mod's file.
    ('image/image.cpp', '        Zzz::File *zzzFile = g_FF8ZzzArchiveMain.openFile(filename + 6);\n',
     '        char modDds[MAX_PATH * 4];   // FF8Recomp: a Demaster mod\'s .dds\n'
     '        if (ff8_demaster_dds(filename + 6, modDds, sizeof(modDds)) != nullptr) {\n'
     '            ret = loadImageContainer(allocator, modDds, targetFormat);\n'
     '            if (ret != nullptr) return ret;\n'
     '            ffnx_warning("%s: cannot read %s\\n", __func__, modDds);\n'
     '        }\n\n'
     '        Zzz::File *zzzFile = g_FF8ZzzArchiveMain.openFile(filename + 6);\n'),
    ('image/image.cpp', '#include "../ff8/remaster.h"\n',
     '#include "../ff8/remaster.h"\n#include "demaster.h"   // FF8Recomp: src/ffnx_port\n'),
    ('ff8/vram.cpp', '\t\t\tstrncpy(tex_header->file.pc_name, filename.c_str(), 511);\n',
     '\t\t\tstrncpy(tex_header->file.pc_name, filename.c_str(), 511);\n'
     '\t\t\ttex_header->file.pc_name[1023] = char(next_psxvram_x / TEXTURE_WIDTH_BPP16 + (next_psxvram_y >= TEXTURE_HEIGHT ? 16 : 0) + 1);   // FF8Recomp: the page (demaster.cpp)\n'),
    ('common.cpp', '\t\tif (hasRemasteredName && ModdedTexture::hasRemasteredArchiveTextureOverride(remasteredFilename + 6))\n',
     '\t\tif (ff8)   // FF8Recomp: a Demaster mod\'s file for the whole page\n'
     '\t\t{\n'
     '\t\t\tconst char *pageName = VREF(tex_header, file.pc_name);\n'
     '\t\t\tif (_strnicmp(pageName, "field/mapdata/", 14) == 0 || _strnicmp(pageName, "battle/a0stg", 12) == 0 || _strnicmp(pageName, "world/dat/", 10) == 0)\n'
     '\t\t\t{\n'
     '\t\t\t\tchar pageFile[MAX_PATH * 4];\n'
     '\t\t\t\tint paletted = 0;\n'
     '\t\t\t\tif (ff8_demaster_page(pageName, int((unsigned char)pageName[1023]) - 1, VREF(tex_header, palette_index), &paletted, pageFile, sizeof(pageFile)) != nullptr)\n'
     '\t\t\t\t{\n'
     '\t\t\t\t\t// one file for every palette is loaded once, as load_normal_texture does\n'
     '\t\t\t\t\tif (!paletted) texture = gl_set->default_texture_id;\n'
     '\t\t\t\t\tif (texture == 0) texture = load_texture_helper(pageFile, VREFP(texture_set, ogl.width), VREFP(texture_set, ogl.height), _stricmp(pageFile + strlen(pageFile) - 4, ".png") == 0, true);\n'
     '\t\t\t\t\tif (texture != 0 && !paletted) gl_set->default_texture_id = texture;\n'
     '\t\t\t\t}\n'
     '\t\t\t}\n'
     '\t\t}\n\n'
     '\t\tif (texture == 0 && hasRemasteredName && ModdedTexture::hasRemasteredArchiveTextureOverride(remasteredFilename + 6))\n'),
    ('common.cpp', '// load modpath texture for tex file, returns true if successful\n',
     '#include "demaster.h"   // FF8Recomp: src/ffnx_port\n'
     'uint32_t load_texture_helper(char* name, uint32_t* width, uint32_t* height, bool useLibPng, bool isSrgb);   // saveload.cpp\n\n'
     '// load modpath texture for tex file, returns true if successful\n'),
    # ---- 4:3 with battles at full height (GitHub #14): FFNx's widescreen code (battles, the
    # world map, the swirl and menus get the whole frame; fields keep their bars) run with a
    # view as wide as the 4:3 frame, so the picture stays 4:3 and only the bars above and below
    # battles and the world map go. FFNx.toml ff8_fill_height = true with aspect_ratio = 0.
    ('cfg.h', 'extern bool enable_uncrop;\n',
     'extern bool enable_uncrop;\nextern bool ff8_fill_height;   // FF8Recomp: 4:3, battles and the world map at full height (#14)\n'),
    ('cfg.cpp', 'bool enable_uncrop;\n', 'bool enable_uncrop;\nbool ff8_fill_height;   // FF8Recomp (#14)\n'),
    ('cfg.cpp', '\tenable_uncrop = config["enable_uncrop"].value_or(false);\n',
     '\tenable_uncrop = config["enable_uncrop"].value_or(false);\n'
     '\tff8_fill_height = config["ff8_fill_height"].value_or(false);   // FF8Recomp (#14)\n'),
    ('common.cpp',
     '\t\twidescreen_enabled = (aspect_ratio == AR_WIDESCREEN_16X9 || aspect_ratio == AR_WIDESCREEN_16X10);\n',
     '\t\twidescreen_enabled = (aspect_ratio == AR_WIDESCREEN_16X9 || aspect_ratio == AR_WIDESCREEN_16X10);\n'
     '\t\tif (ff8 && ff8_fill_height && aspect_ratio == AR_ORIGINAL)\n'
     '\t\t{\n'
     '\t\t\t// FF8Recomp (#14): the widescreen code with a 4:3 view: battles and the world map fill the height\n'
     '\t\t\twidescreen_enabled = true;\n'
     '\t\t\twide_viewport_x = 0;\n'
     '\t\t\twide_viewport_width = 640;\n'
     '\t\t\twide_game_width = 640;\n'
     '\t\t}\n'),
    ('ff8/widescreen.cpp',
     '\tff8_externals.menu_viewport[2].scale_x = 2.0;\n\tff8_externals.menu_viewport[2].offset_x = -64.0;\n',
     '\tif (wide_viewport_width > 640)   // FF8Recomp: not with a 4:3 view (ff8_fill_height, #14)\n'
     '\t{\n'
     '\t\tff8_externals.menu_viewport[2].scale_x = 2.0;\n'
     '\t\tff8_externals.menu_viewport[2].offset_x = -64.0;\n'
     '\t}\n'),
]

# ---- GitHub #20 (0.3.1): the TexturePacker map travels with save states. Applied by hand to the tree.
TP_SS_CODE = '// FF8Recomp (GitHub #20): save states. The texture map is host state of one launch: which image\n// data pointer (guest memory) is which VRAM rectangle, which texture sits where in the VRAM, and\n// the textures with their HD images. A state from another moment or launch brings back guest\n// memory with other pointers and another VRAM layout; matching it against this launch\'s map gave\n// textures from somewhere else (flat colours, wrong characters) until the next field or battle\n// loaded. So the map is saved with the state and made again from it on load: the VRAM layout\n// as it was, each texture made the way it was made (its HD images loaded again). World map\n// redirections (setTextureRedirection) are not made again: those textures show their usual image.\nnamespace {\nstruct SsWriter {\n\tstd::vector<uint8_t> &o;\n\ttemplate <typename T> void put(const T &v) { const uint8_t *p = (const uint8_t *)&v; o.insert(o.end(), p, p + sizeof(T)); }\n\tvoid bytes(const void *p, size_t n) { if (n) o.insert(o.end(), (const uint8_t *)p, (const uint8_t *)p + n); }\n\tvoid str(const std::string &s) { put(uint32_t(s.size())); bytes(s.data(), s.size()); }\n\tvoid infos(const TexturePacker::TextureInfos &t) { put(int32_t(t.x())); put(int32_t(t.y())); put(int32_t(t.w())); put(int32_t(t.h())); put(int32_t(t.bpp())); put(uint8_t(t.hasMultiBpp())); }\n};\nstruct SsReader {\n\tconst uint8_t *p, *end;\n\tbool ok = true;\n\ttemplate <typename T> T get() { T v{}; if (size_t(end - p) < sizeof(T)) { ok = false; return v; } memcpy(&v, p, sizeof(T)); p += sizeof(T); return v; }\n\tbool bytes(void *d, size_t n) { if (size_t(end - p) < n) { ok = false; return false; } if (n) memcpy(d, p, n); p += n; return true; }\n\tstd::string str() { uint32_t n = get<uint32_t>(); if (!ok || size_t(end - p) < n) { ok = false; return std::string(); } std::string s((const char *)p, n); p += n; return s; }\n\tTexturePacker::TextureInfos infos() {\n\t\tint32_t x = get<int32_t>(), y = get<int32_t>(), w = get<int32_t>(), h = get<int32_t>(), bpp = get<int32_t>();\n\t\tuint8_t multi = get<uint8_t>();\n\t\tif (x < 0) return TexturePacker::TextureInfos();\n\t\treturn TexturePacker::TextureInfos(x, y, w, h, Tim::Bpp(bpp), multi != 0);\n\t}\n};\nconstexpr uint32_t SS_MAGIC = 0x314B5054;   // "TPK1"\n}\n\nvoid TexturePacker::ssSave(std::vector<uint8_t> &out) const\n{\n\tSsWriter w{out};\n\tw.put(SS_MAGIC);\n\t// image data -> VRAM rectangle: the game\'s image data is guest memory (below 4 GB)\n\tuint32_t n = 0;\n\tfor (const auto &kv : _tiledTexs) if (uintptr_t(kv.first) <= 0xFFFFFFFFu) n++;\n\tw.put(n);\n\tfor (const auto &kv : _tiledTexs) {\n\t\tif (uintptr_t(kv.first) > 0xFFFFFFFFu) continue;\n\t\tw.put(uint32_t(uintptr_t(kv.first)));\n\t\tw.infos(kv.second);\n\t\tw.put(uint32_t(kv.second.palettes.size()));\n\t\tfor (const auto &pal : kv.second.palettes) { w.put(pal.first); w.infos(pal.second); }\n\t}\n\t// the VRAM\'s texture ids, run-length\n\tstd::vector<std::pair<uint32_t, uint32_t>> runs;\n\tfor (ModdedTextureId id : _vramTextureIds) {\n\t\tif (!runs.empty() && runs.back().first == id) runs.back().second++;\n\t\telse runs.emplace_back(id, 1);\n\t}\n\tw.put(uint32_t(runs.size()));\n\tfor (const auto &r : runs) { w.put(r.first); w.put(r.second); }\n\t// the textures and how each was made\n\tw.put(uint32_t(_textures.size()));\n\tfor (const auto &kv : _textures) {\n\t\tconst IdentifiedTexture &t = kv.second;\n\t\tconst IdentifiedTexture::Recipe &r = t.recipe;\n\t\tw.put(kv.first);\n\t\tw.str(t.name()); w.str(t.remasteredName());\n\t\tw.infos(t.texture()); w.infos(t.palette());\n\t\tw.put(int32_t(r.kind)); w.put(int32_t(r.textureCount)); w.put(uint8_t(r.hasRgba)); w.bytes(r.rgba, 4);\n\t\tw.put(int32_t(r.bgX)); w.put(int32_t(r.bgY)); w.put(int32_t(r.bgW)); w.put(int32_t(r.bgH)); w.put(int32_t(r.bgMaxW));\n\t\tw.put(uint32_t(r.tiles.size())); w.bytes(r.tiles.data(), r.tiles.size() * sizeof(Tile));\n\t\tw.str(r.extension);\n\t\tw.put(int32_t(t.currentAnimationFrame())); w.put(uint8_t(t.ssAnimated()));\n\t\tw.put(uint32_t(t.ssFrames().size())); w.bytes(t.ssFrames().data(), t.ssFrames().size() * sizeof(uint64_t));\n\t}\n}\n\nbool TexturePacker::ssLoad(const uint8_t *data, size_t size)\n{\n\tSsReader r{data, data + size};\n\tif (r.get<uint32_t>() != SS_MAGIC || !r.ok) return false;\n\n\tstd::unordered_map<const uint8_t *, TiledTex> tiled;\n\tuint32_t n = r.get<uint32_t>();\n\tfor (uint32_t i = 0; i < n && r.ok; i++) {\n\t\tconst uint8_t *key = (const uint8_t *)uintptr_t(r.get<uint32_t>());\n\t\tTextureInfos ti = r.infos();\n\t\tTiledTex tt(ti.x(), ti.y(), ti.w(), ti.h(), ti.bpp());\n\t\tuint32_t pals = r.get<uint32_t>();\n\t\tfor (uint32_t k = 0; k < pals && r.ok; k++) { uint8_t idx = r.get<uint8_t>(); tt.palettes[idx] = r.infos(); }\n\t\ttiled[key] = tt;\n\t}\n\tstd::vector<ModdedTextureId> vram;\n\tvram.reserve(VRAM_WIDTH * VRAM_HEIGHT);\n\tuint32_t runs = r.get<uint32_t>();\n\tfor (uint32_t i = 0; i < runs && r.ok; i++) {\n\t\tModdedTextureId id = r.get<uint32_t>();\n\t\tuint32_t count = r.get<uint32_t>();\n\t\tif (vram.size() + count > size_t(VRAM_WIDTH * VRAM_HEIGHT)) { r.ok = false; break; }\n\t\tvram.insert(vram.end(), count, id);\n\t}\n\tif (!r.ok || vram.size() != size_t(VRAM_WIDTH * VRAM_HEIGHT)) return false;\n\n\tclearTextures();\n\tclearTiledTexs();\n\t_tiledTexs = std::move(tiled);\n\n\tuint32_t count = r.get<uint32_t>(), made = 0, withImages = 0;\n\tfor (uint32_t i = 0; i < count && r.ok; i++) {\n\t\tModdedTextureId id = r.get<uint32_t>();\n\t\tstd::string name = r.str(), remastered = r.str();\n\t\tTextureInfos texture = r.infos(), palette = r.infos();\n\t\tIdentifiedTexture::Recipe rec;\n\t\trec.kind = r.get<int32_t>(); rec.textureCount = r.get<int32_t>(); rec.hasRgba = r.get<uint8_t>() != 0; r.bytes(rec.rgba, 4);\n\t\trec.bgX = r.get<int32_t>(); rec.bgY = r.get<int32_t>(); rec.bgW = r.get<int32_t>(); rec.bgH = r.get<int32_t>(); rec.bgMaxW = r.get<int32_t>();\n\t\tuint32_t tiles = r.get<uint32_t>();\n\t\tif (!r.ok || size_t(r.end - r.p) < size_t(tiles) * sizeof(Tile)) { r.ok = false; break; }\n\t\trec.tiles.resize(tiles); r.bytes(rec.tiles.data(), tiles * sizeof(Tile));\n\t\trec.extension = r.str();\n\t\tint32_t frameId = r.get<int32_t>(); bool animated = r.get<uint8_t>() != 0;\n\t\tuint32_t frames = r.get<uint32_t>();\n\t\tif (!r.ok || size_t(r.end - r.p) < size_t(frames) * sizeof(uint64_t)) { r.ok = false; break; }\n\t\tstd::vector<uint64_t> frameKeys(frames); r.bytes(frameKeys.data(), frames * sizeof(uint64_t));\n\n\t\tIdentifiedTexture tex;\n\t\tif (rec.kind == 2) {\n\t\t\ttex = IdentifiedTexture(name.c_str(), TextureInfos(rec.bgX, rec.bgY, rec.bgW, rec.bgH, Tim::Bpp16, true));\n\t\t\ttex.recipe = rec;\n\t\t\tTextureBackground *mod = new TextureBackground(tex, rec.tiles);\n\t\t\tchar found[16] = {};\n\t\t\tif (mod->createImages(rec.extension.empty() ? nullptr : rec.extension.c_str(), found)) tex.setMod(mod);\n\t\t\telse delete mod;\n\t\t} else {\n\t\t\ttex = IdentifiedTexture(name.empty() ? nullptr : name.c_str(), texture, palette, remastered.empty() ? nullptr : remastered.c_str());\n\t\t\ttex.recipe = rec;\n\t\t\tif (rec.kind == 1 && !name.empty() && rec.textureCount != 0) {\n\t\t\t\tTextureModStandard *mod = new TextureModStandard(tex);\n\t\t\t\tif (mod->createImages(rec.textureCount, 1, rec.hasRgba ? rec.rgba : nullptr)) tex.setMod(mod);\n\t\t\t\telse delete mod;\n\t\t\t}\n\t\t}\n\t\ttex.ssSetAnimation(frameId, animated, frameKeys);\n\t\tif (tex.mod() != nullptr) withImages++;\n\t\t_textures[id] = tex;\n\t\tmade++;\n\t}\n\t_vramTextureIds = std::move(vram);\n\tffnx_info("savestate: texture map made again: %u textures (%u with images), %u image data blocks%s\\n",\n\t\tmade, withImages, uint32_t(_tiledTexs.size()), r.ok ? "" : " (cut short)");\n\treturn r.ok;\n}\n\nvoid TexturePacker::IdentifiedTexture::ssSetAnimation(int frameId, bool animated, const std::vector<uint64_t> &frames)\n{\n\t_frames = frames;\n\t_frameId = frameId;\n\t_isAnimated = animated;\n\tif (animated)\n\t{\n\t\tif (TextureModStandard *mod = dynamic_cast<TextureModStandard *>(_mod))\n\t\t{\n\t\t\tmod->setCurrentAnimationFrame(_frameId);\n\t\t}\n\t}\n}\n\n'
FF8_EDITS += [
    ('ff8/texture_packer.h',
     '\t\tinline int currentAnimationFrame() const {\n\t\t\treturn _frameId;\n\t\t}\n\tprivate:\n\t\tTextureInfos _texture, _palette;\n',
     '\t\tinline int currentAnimationFrame() const {\n\t\t\treturn _frameId;\n\t\t}\n\t\t// FF8Recomp (GitHub #20): how this texture was made, so a save state can make it again\n\t\tstruct Recipe {\n\t\t\tint kind = 0;   // 0: no image of its own, 1: setTexture, 2: setTextureBackground\n\t\t\tint textureCount = -1;\n\t\t\tbool hasRgba = false;\n\t\t\tint8_t rgba[4] = {};\n\t\t\tint bgX = 0, bgY = 0, bgW = 0, bgH = 0, bgMaxW = 0;\n\t\t\tstd::vector<Tile> tiles;\n\t\t\tstd::string extension;\n\t\t} recipe;\n\t\tinline bool ssAnimated() const { return _isAnimated; }\n\t\tinline const std::vector<uint64_t> &ssFrames() const { return _frames; }\n\t\tvoid ssSetAnimation(int frameId, bool animated, const std::vector<uint64_t> &frames);\n\tprivate:\n\t\tTextureInfos _texture, _palette;\n'),
    ('ff8/texture_packer.h',
     '\tstatic void debugSaveTexture(',
     "\t// FF8Recomp (GitHub #20): this launch's texture map, saved with a save state and made again on load\n\tvoid ssSave(std::vector<uint8_t> &out) const;\n\tbool ssLoad(const uint8_t *data, size_t n);\n\tstatic void debugSaveTexture("),
    ('ff8/texture_packer.cpp',
     '\tIdentifiedTexture tex(name, texture, palette, remasteredName);\n',
     '\tIdentifiedTexture tex(name, texture, palette, remasteredName);\n\ttex.recipe.kind = 1;   // FF8Recomp (GitHub #20): for save states\n\ttex.recipe.textureCount = textureCount;\n\tif (rgbaModifier != nullptr) { tex.recipe.hasRgba = true; memcpy(tex.recipe.rgba, rgbaModifier, 4); }\n'),
    ('ff8/texture_packer.cpp',
     '\tIdentifiedTexture tex(name, TextureInfos(x, y, w, h, Tim::Bpp16, true));\n',
     '\tIdentifiedTexture tex(name, TextureInfos(x, y, w, h, Tim::Bpp16, true));\n\ttex.recipe.kind = 2;   // FF8Recomp (GitHub #20): for save states\n\ttex.recipe.bgX = x; tex.recipe.bgY = y; tex.recipe.bgW = w; tex.recipe.bgH = h; tex.recipe.bgMaxW = maxW;\n\ttex.recipe.tiles = mapTiles;\n\tif (extension != nullptr) tex.recipe.extension = extension;\n'),
    ('ff8/texture_packer.cpp', 'void TexturePacker::IdentifiedTexture::setCurrentAnimationFrame(int frameId)\n', TP_SS_CODE + 'void TexturePacker::IdentifiedTexture::setCurrentAnimationFrame(int frameId)\n'),
]

# ---- touch battle menu (FF7Recomp 2.0.2 parity): FF8 battle 2D draws go through companion_render.cpp too,
# which leaves the game's battle windows off the top screen while the bottom screen shows the menu. Applied by hand.
FF8_EDITS += [
    ('gl/gl.cpp',
     'if (!ff8 && vertextype == TLVERTEX && mode == MODE_BATTLE) ffnx_companion_route_2d(vertices, vertexcount);',
     'if (vertextype == TLVERTEX && mode == MODE_BATTLE) ffnx_companion_route_2d(vertices, vertexcount);   // FF8: the touch battle menu hides the windows'),
]

# ---- battle save states (0.4.3): two hooks put FFNx's function into a game cell while the game runs and keep the
# game's own one in a host variable: the battle effect wrapper (effect_camera.cpp) and the world map polygon test
# (uv_patch.cpp). A save state brings the cell back, not the variable: a battle state loaded after a fresh start
# called a null function on the first spell or attack effect. src/ffnx_port/savestate_ffnx.cpp saves them with the
# state through these. Applied by hand.
FF8_EDITS += [
    ('ff8/battle/effect_camera.cpp',
     'void ff8_battle_effect_camera_init()\n{\n',
     '// FF8Recomp: save states (src/ffnx_port/savestate_ffnx.cpp): the game keeps the wrapper above in place of the\n'
     '// loaded effect\'s own function, so a state keeps which function and effect that is.\n'
     'void ff8_battle_effect_camera_ss_get(uint32_t *out) { out[0] = effect_camera_original_init.va(); out[1] = uint32_t(effect_camera_effect_id); }\n'
     'void ff8_battle_effect_camera_ss_set(const uint32_t *in)\n{\n'
     '\teffect_camera_original_init = guest::gfn<int(ff8_battle_magic_cast_context *)>::from_va(in[0]);\n'
     '\teffect_camera_effect_id = int(in[1]);\n}\n\n'
     'void ff8_battle_effect_camera_init()\n{\n'),
    ('ff8/uv_patch.cpp',
     'void uv_patch_init()\n{\n',
     '// FF8Recomp: save states (src/ffnx_port/savestate_ffnx.cpp): the world map keeps current_polygon_condition in place\n'
     '// of its own polygon test, so a state keeps that test and whether there was one.\n'
     'void uv_patch_ss_get(uint32_t *out)\n{\n'
     '\tout[0] = uint32_t(uintptr_t(current_polygon_condition_old));\n'
     '\tout[1] = old_dword_2045C90_value ? 1 : 0;\n'
     '\tout[2] = uint32_t(current_polygon);\n'
     '\tout[3] = current_block_data_start ? ffnx_va(current_block_data_start) : 0;\n}\n'
     'void uv_patch_ss_set(const uint32_t *in)\n{\n'
     '\tcurrent_polygon_condition_old = (void *)uintptr_t(in[0]);\n'
     '\told_dword_2045C90_value = in[1] != 0;\n'
     '\tcurrent_polygon = int(in[2]);\n'
     '\tcurrent_block_data_start = (uint8_t *)uintptr_t(in[3]);\n}\n\n'
     'void uv_patch_init()\n{\n'),
]

# GitHub #25: L3 then A (FF7Recomp's battle enhancement) switches FF8's frame rate between Original speed and
# Fast battles during play (src/ffnx_port/boosters.cpp). Applied by hand.
FF8_EDITS += [
    ('gamehacks.cpp',
     '\t\t\t\textern void ff7_boosters_toggle_battle();\n\t\t\t\tff7_boosters_toggle_battle();\n',
     '\t\t\t\textern void ff7_boosters_toggle_battle();\n'
     '\t\t\t\textern void ff8_boosters_frame_rate_toggle();   // FF8Recomp (#25): Original speed <-> Fast battles\n'
     '\t\t\t\tif (ff8) ff8_boosters_frame_rate_toggle(); else ff7_boosters_toggle_battle();\n'),
]

# GitHub #29: a field movie's end. Field scripts wait for the movie's frame (field var 80, savemap current_frame, which
# the game copies from get_movie_frame each field frame while the movie plays). The original player counted every
# frame, so the last value the scripts saw was the camera data's frame count. FFNx's FFmpeg player follows the clock
# and skips late frames, so a short movie could stop before the frames a script waits for were ever reported: Balamb
# Garden 2F on disc 2 (bg2f_21, disc01_30: 119 frames, the script waits for 118) then kept control off for good.
# When a field movie stops, the scripts now see at least its last frame, as with the original player. Applied by hand.
FF8_EDITS += [
    ('movies.cpp',
     '\telse if(ff8_externals.movie_object->movie_intro_pak)\n\t\tret = ff8_stop_movie();\n\telse\n\t\tret = ff8_externals.sub_5304B0();\n',
     '\telse if(ff8_externals.movie_object->movie_intro_pak)\n\t\tret = ff8_stop_movie();\n\telse\n\t{\n'
     '\t\t// FF8Recomp (GitHub #29): field scripts saw every frame up to the last with the original player\n'
     '\t\tuint32_t &script_frame = (*ff8_externals.savemap_field)->current_frame;\n'
     '\t\tconst uint32_t last_frame = ff8_externals.movie_object->movie_total_frames;\n'
     '\t\tif (script_frame < last_frame)\n\t\t{\n'
     '\t\t\tffnx_info("movie: ended with field scripts at frame %u of %u, now %u\\n", script_frame, last_frame, last_frame);\n'
     '\t\t\tscript_frame = last_frame;\n\t\t}\n'
     '\t\tret = ff8_externals.sub_5304B0();\n\t}\n'),
]

# FF7Recomp parity (2.0.22-2.0.27, its #123/#124): catch-up frame skipping at normal speed. FFNx's FF8 limiter paced
# each frame from when the last one ended, so time lost on a slow frame was never won back. While catch-up is on
# (src/ffnx_port/boosters.cpp), the next deadline is one period after the last one (at most 3 owed; after a stall of
# 8+ periods it paces from now), and the skipping follows what it still owes. The music fade timer keeps the real
# time between frames. Frames that are not drawn also skip FFNx's CPU side of drawing. Applied by hand.
FF8_EDITS += [
    ('ff8_opengl.cpp',
     'int ff8_limit_fps()\n{\n\tstatic time_t last_gametime;\n',
     '#ifdef FFNX_ANDROID\n'
     'extern "C" int ffnx_catch_up_bank(double rate);      // FF8Recomp: src/ffnx_port/boosters.cpp (catch-up)\n'
     'extern "C" void ffnx_catch_up_owed(double periods);\n'
     '#endif\n\n'
     'int ff8_limit_fps()\n{\n\tstatic time_t last_gametime;\n'
     '\tstatic time_t last_shown;   // FF8Recomp: when the last frame really ended (last_gametime may be banked back)\n'),
    ('ff8_opengl.cpp',
     '\t*ff8_externals.time_volume_change_related_1A78BE0 = (1000.0 / game_object->countspersecond) * qpc_diff_time(&gametime, &last_gametime, nullptr);\n',
     '\t*ff8_externals.time_volume_change_related_1A78BE0 = (1000.0 / game_object->countspersecond) * qpc_diff_time(&gametime, &last_shown, nullptr);\n'),
    ('ff8_opengl.cpp',
     '\tdo qpc_get_time(&gametime);\n'
     '\twhile (gametime > last_gametime && qpc_diff_time(&gametime, &last_gametime, nullptr) < frame_time);\n'
     '\n\tlast_gametime = gametime;\n',
     '#ifdef FFNX_ANDROID\n'
     '\tconst int bank = ffnx_catch_up_bank(framerate);   // FF8Recomp: periods of lost time it may keep owing\n'
     '#endif\n'
     '\tdo qpc_get_time(&gametime);\n'
     '\twhile (gametime > last_gametime && qpc_diff_time(&gametime, &last_gametime, nullptr) < frame_time);\n'
     '\n'
     '#ifdef FFNX_ANDROID\n'
     '\t// FF8Recomp: catch-up. While it is on, the next deadline is one period after this one, so frames run\n'
     '\t// without waiting until the game is back on time; at most `bank` periods stay owed, and after a stall\n'
     '\t// (8+ periods late: loading) it paces from now again.\n'
     '\t{\n'
     '\t\tconst double late = gametime > last_gametime ? (double)qpc_diff_time(&gametime, &last_gametime, nullptr) - frame_time : 0.0;\n'
     '\t\tconst double owed = (bank > 0 && late > 0.0 && late < 8.0 * frame_time) ? std::min(late, bank * frame_time) : 0.0;\n'
     '\t\tlast_gametime = gametime - (time_t)owed;\n'
     '\t\tffnx_catch_up_owed(owed / frame_time);   // the skipping follows it\n'
     '\t}\n'
     '#else\n'
     '\tlast_gametime = gametime;\n'
     '#endif\n'
     '\tlast_shown = gametime;\n'),
    ('renderer.cpp',
     'static bool ffnx_skip_frame;                          // this frame is not drawn\n#endif\n',
     'static bool ffnx_skip_frame;                          // this frame is not drawn\n'
     'extern "C" bool ffnx_undrawn_lite();                // boosters.cpp: FF7_UNDRAWN_FULL=1 turns the early outs off\n'
     '// FF8Recomp (catch-up): a frame that is not drawn skips the CPU side of drawing too (gl.cpp)\n'
     'extern "C" bool ffnx_frame_is_skipped() { return ffnx_skip_frame && ffnx_undrawn_lite(); }\n'
     '#endif\n'),
    ('renderer.cpp',
     '    const bool companionDraw = ffnx_companion_take_draw(&drawViewId);\n'
     '    if (companionDraw) {}\n',
     '    const bool companionDraw = ffnx_companion_take_draw(&drawViewId);\n'
     '    if (ffnx_frame_is_skipped()) {     // FF8Recomp (catch-up): not drawn: no uniforms, textures or state either\n'
     '        bgfx::discard(keepBindings ? BGFX_DISCARD_STATE : BGFX_DISCARD_ALL);\n'
     '        internalState.bHasDrawBeenDone = true;\n'
     '        internalState.bTexturesBound = false;\n'
     '        return;\n'
     '    }\n'
     '    if (companionDraw) {}\n'),
    ('gl/gl.cpp',
     '\t//// upload vertex data\n'
     '\tnewRenderer.bindVertexBuffer(vertices, normals, vertexcount);\n'
     '\tnewRenderer.bindIndexBuffer(indices, count);\n',
     '\t//// upload vertex data\n'
     '#ifdef FFNX_ANDROID\n'
     '\tif (!ffnx_frame_is_skipped())   // FF8Recomp (catch-up): nothing is submitted on a frame not drawn\n'
     '\t{\n'
     '#endif\n'
     '\tnewRenderer.bindVertexBuffer(vertices, normals, vertexcount);\n'
     '\tnewRenderer.bindIndexBuffer(indices, count);\n'
     '#ifdef FFNX_ANDROID\n'
     '\t}\n'
     '#endif\n'),
    ('gl/gl.cpp',
     'void ffnx_companion_route_2d(const struct nvertex *v, uint32_t n);   // FF7Recomp: src/ffnx_port/companion_render.cpp\n',
     'void ffnx_companion_route_2d(const struct nvertex *v, uint32_t n);   // FF7Recomp: src/ffnx_port/companion_render.cpp\n'
     'extern "C" bool ffnx_frame_is_skipped();             // FF8Recomp (catch-up): renderer.cpp\n'),
    # FF7Recomp #114 (parity): RetroArch shader presets through librashader (src/ffnx_port/slang.cpp,
    # patches/bgfx/0008). After the post pass, an empty view on the main screen hands the game's
    # frame and the picture's rectangle to the preset (Vulkan: patches/bgfx/0008; OpenGL ES since
    # #125: patches/bgfx/0009).
    ('renderer.cpp', 'void Renderer::renderFrame()\n{\n',
     '#ifdef FFNX_ANDROID\n'
     'extern "C" int ff7_slang_active(void);   // FF7Recomp (#114): src/ffnx_port/slang.cpp\n'
     'extern "C" uint16_t ff7_slang_view, ff7_slang_texture;\n'
     'extern "C" float ff7_slang_rect[4];\n'
     '#endif\n'
     'void Renderer::renderFrame()\n{\n'),
    ('renderer.cpp',
     '        draw();\n'
     '\n'
     '        setBlendMode();\n'
     '    }\n'
     '};\n',
     '        draw();\n'
     '\n'
     '        setBlendMode();\n'
     '    }\n'
     '#ifdef FFNX_ANDROID\n'
     '    // FF7Recomp (#114): a RetroArch shader preset draws the frame over the picture\n'
     '    ff7_slang_view = UINT16_MAX;\n'
     '    if (ff7_slang_active() && (bgfx::getRendererType() == bgfx::RendererType::Vulkan || bgfx::getRendererType() == bgfx::RendererType::OpenGLES))   // FF7Recomp (#125): OpenGL ES too\n'
     '    {\n'
     '        const float ff7rW = widescreen_enabled ? wide_game_width : game_width;\n'
     '        const float ff7rH = widescreen_enabled ? wide_game_height : game_height;\n'
     '        ff7_slang_rect[0] = x0 / ff7rW;\n'
     '        ff7_slang_rect[1] = y0 / ff7rH;\n'
     '        ff7_slang_rect[2] = (x2 - x0) / ff7rW;\n'
     '        ff7_slang_rect[3] = (y1 - y0) / ff7rH;\n'
     '        ff7_slang_texture = frameTexture.idx;\n'
     '        backendViewId++;\n'
     '        ff7_slang_view = backendViewId;\n'
     '        bgfx::setViewFrameBuffer(backendViewId, BGFX_INVALID_HANDLE);\n'
     '        bgfx::setViewRect(backendViewId, 0, 0, window_size_x, window_size_y);\n'
     '        bgfx::setViewClear(backendViewId, BGFX_CLEAR_NONE);\n'
     '        bgfx::touch(backendViewId);\n'
     '    }\n'
     '#endif\n'
     '};\n'),
]

# ---- FF7Recomp 2.0.37/2.0.38 parity (Sharpen; post shaders kept over a shader mod's). Applied by hand.
SHARPEN_FUNCS = """// FF7Recomp (#132): contrast-adaptive sharpening
vec3 ff7rSharpen(vec2 uv, vec3 c, float amount)
{
	vec2 px = vec2(1.0, 1.0) / vec2(textureSize(tex_0, 0));
	vec3 n = texture2D(tex_0, uv - vec2(0.0, px.y)).rgb;
	vec3 s = texture2D(tex_0, uv + vec2(0.0, px.y)).rgb;
	vec3 w = texture2D(tex_0, uv - vec2(px.x, 0.0)).rgb;
	vec3 e = texture2D(tex_0, uv + vec2(px.x, 0.0)).rgb;
	vec3 lo = min(c, min(min(n, s), min(w, e)));
	vec3 hi = max(c, max(max(n, s), max(w, e)));
	vec3 room = sqrt(clamp(min(lo, vec3_splat(1.0) - hi) / max(hi, vec3_splat(0.001)), 0.0, 1.0));
	vec3 k = room * (-amount / mix(8.0, 5.0, amount));
	return clamp((c + (n + s + w + e) * k) / (vec3_splat(1.0) + 4.0 * k), 0.0, 1.0);
}

"""
SHARPEN_READ = (
    '\tvec4 color = texture2D(tex_0, v_texcoord0.xy);\n'
    '\t// FF7Recomp (#132): Settings > Display > Sharpen\n'
    '\tfloat ff7rSharp = floor(FSHDRFlags.w / 4.0) / 10.0;\n'
    '\tif (ff7rSharp > 0.0) color.rgb = ff7rSharpen(v_texcoord0.xy, color.rgb, ff7rSharp);\n'
)
FF8_EDITS += [
    # FF7Recomp 2.0.37 (#132 there): Settings > Display > Sharpen, contrast-adaptive sharpening in the
    # post shaders. FSHDRFlags.w = 4 * sharpen (0..10); FF8's CRT filter uses only .z.
    ('cfg.h', 'extern long crt_style;   // FF7Recomp (#114)\n',
     'extern long crt_style;   // FF7Recomp (#114)\nextern long sharpen;   // FF7Recomp (#132)\n'),
    ('cfg.cpp', 'long crt_style;   // FF7Recomp (#114)\n',
     'long crt_style;   // FF7Recomp (#114)\nlong sharpen;   // FF7Recomp (#132)\n'),
    ('cfg.cpp', '\tcrt_style = config["crt_style"].value_or(0);',
     '\tsharpen = config["sharpen"].value_or(0);   // FF7Recomp (#132): 0 off .. 10\n'
     '\tif (sharpen < 0 || sharpen > 10) sharpen = 0;\n'
     '\tcrt_style = config["crt_style"].value_or(0);'),
    ('renderer.cpp',
     '        crt_filter ? 1.0f + (float)crt_style : 0.0f,   // FF7Recomp: the post shaders\' CRT filter and its style (#114)\n'
     '#else\n'
     '        NULL,\n'
     '#endif\n'
     '        NULL\n',
     '        crt_filter ? 1.0f + (float)crt_style : 0.0f,   // FF7Recomp: the post shaders\' CRT filter and its style (#114)\n'
     '        4.0f * (float)sharpen   // FF7Recomp (#132)\n'
     '#else\n'
     '        NULL,\n'
     '        NULL\n'
     '#endif\n'),
    # FF7Recomp 2.0.38 (#132 there): a shader mod's copies of the post shaders have neither Sharpen nor the CRT filter.
    ('renderer.cpp',
     'void Renderer::updateRendererShaderPaths()\n{\n',
     '#ifdef FFNX_ANDROID\n'
     'extern "C" void ff7_mods_keep_post_shaders(int on);   // FF7Recomp (#132): src/mods/mods.cpp\n'
     '#endif\n'
     'void Renderer::updateRendererShaderPaths()\n{\n'
     '#ifdef FFNX_ANDROID\n'
     '    ff7_mods_keep_post_shaders(crt_filter || sharpen > 0);   // FF7Recomp (#132)\n'
     '#endif\n'),
    ('../misc/FFNx.post.frag', '\tvec4 color = texture2D(tex_0, v_texcoord0.xy);\n', SHARPEN_READ),
    ('../misc/FFNx.post.ntscj.frag', '\tvec4 color = texture2D(tex_0, v_texcoord0.xy);\n', SHARPEN_READ),
    ('../misc/FFNx.post.frag', 'void main()\n{\n', SHARPEN_FUNCS + 'void main()\n{\n'),
    ('../misc/FFNx.post.ntscj.frag', 'void main()\n{\n', SHARPEN_FUNCS + 'void main()\n{\n'),
]

# ---- FF7Recomp 2.0.37 parity (#116 there: replayed cached sounds). Applied by hand.
FF8_EDITS += [
    # FF7Recomp 2.0.37 (#116 there): a sound played again on its channel while it still sounds reused
    # its cached stream, whose one decoder then fed two voices: each got half the sound, and the one
    # that met the end first never counted as ended. The old voice is stopped first, and a stream with
    # nothing more to give has ended.
    ('audio.cpp',
     '\tif (cached && stream->mStream->loop_flag && _engine.isValidVoiceHandle(options->handle)) return true;\n',
     '\tif (cached && stream->mStream->loop_flag && _engine.isValidVoiceHandle(options->handle)) return true;\n'
     '#ifdef FFNX_ANDROID\n'
     '\tif (cached) _engine.stopAudioSource(*stream);   // FF7Recomp (#116)\n'
     '\t{   // FF7Recomp (#116): the log shows it when sounds pile up\n'
     '\t\tstatic uint32_t logged;\n'
     '\t\tconst unsigned voices = _engine.getVoiceCount();\n'
     '\t\tif (voices >= 40 && (!logged || frame_counter - logged > 1800))\n'
     '\t\t{\n'
     '\t\t\tlogged = frame_counter ? frame_counter : 1;\n'
     '\t\t\tfprintf(stderr, "[audio] %u sounds playing at once (%u heard)\\n", voices, _engine.getActiveVoiceCount());\n'
     '\t\t}\n'
     '\t}\n'
     '#endif\n'),
    ('audio/vgmstream/vgmstream.cpp',
     '\t\tmOffset += sample_count;\n',
     '\t\tmOffset += sample_count;\n'
     '#ifdef FFNX_ANDROID\n'
     '\t\tif (sample_count <= 0 && aSamplesToRead > 0 && !(mFlags & AudioSourceInstance::LOOPING)) mOffset = mParent->mSampleCount;   // FF7Recomp (#116): the data ran out, so it has ended\n'
     '#endif\n'),
]
