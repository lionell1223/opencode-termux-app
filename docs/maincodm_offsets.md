# maincodm GLOBAL - offsets from source (hooks.h / CLASS.h)

Source: `/storage/emulated/0/## maincodm GLOBAL/app/src/main/jni`
Cross-check: these offsets match the offset table recovered from `libZAGl.so`
(SHA-256 `be3be400…32da`) exactly - the .so is this project compiled.

All offsets are **module-relative** (add `libanogs.so` or `libunity.so` load base).

## ANogs hooks / bypasses (hooks.h)

| Offset | Target | Action |
|---|---|---|
| `0x204100` | libanogs | `BYPASS` - hook with `hook_bypass`, which returns `false` |
| `0x497E64` | libanogs | `DOSHOOK` -> `hooked_sub_497E64`, which returns `0` |
| `0x41BA40` | libanogs | `DOSHOOK` -> `hooked_sub_41BA40`, which returns immediately |

`BYPASS(offset)` = ShadowHook inline hook to `hook_bypass` (always false).
`PATCH(offset)` (defined, moves `0xD2800000; 0xD65F03C0` = `mov x0,#0; ret` into libanogs) is available but not called in hooks.h.

## libunity hooks (hooks.h, in install order)

| Offset | Hook | Feature |
|---|---|---|
| `0x8857C58` | `hook_IllusionTick` | Misdirection (forces `instance+0x41 = true`) |
| `0x6E6C870` | `hooked_GameUIScene_OnKickOff` | Anti-kick (GameUIScene.OnKickOff) |
| `0x427E2C4` | `CSLobby_Offline_Ntf_R_Hook` | Anti-kick (clears reason 1001 at `result+0x18`) |
| `0x556EDB8` | `hook_OnKickOff_Lobby` | Kick-all |
| `0x66F9AF4` | `hook_OnResDSLogout` | Suppress DS logout |
| `0x92C7198` | `hook_Tick` | Fast loot (zeroes countdown at `instance+0x40`) |
| `0x6B7C70C` | `hook_CheckCrouch` | No crouch |
| `0x4E9172C` | `hooked_get_deltaTime` | Speed hack |
| `0x4ECF71C` | `hooked_get_fixedDeltaTime` | Speed hack |
| `0x502F4EC` | `h_OnReSpawnPlayer` | Wallhack (calls `libunity+0x5238858(instance, true)`) |
| `0xA08A4C0` | `hook_GetFrameRateValue` | Force 120/40 FPS |
| `0xA088E94` | `hooked_SetUltraFrameRateDeviceInfo` | Unlock FPS (240/165/100) |
| `0x505A3B0` | `hook_get_m_PhysSkisMaxSpeed` | Snowboard speed |
| `0x9C69CA4` | `hook_GetMaxFov_3p` | FOV (3rd person) |
| `0x9C699D0` | `hook_GetMaxFov_1p` | FOV (1st person) |
| `0x5267BC4` | `hook_CalcSwimmingSpeedScale` | Fast swim (x3) |
| `0xA08B3F4` | `hook_SetEnableVSync` | Disable VSync |
| `0xA09BA18` | `hook_get_EnableVulkan` | Disable Vulkan |
| `0xA09BC08` | `hook_ShouldCurDeviceEnableVK` | Disable Vulkan |
| `0xA09BF7C` | `hook_set_EnableVulkan` | Force Vulkan off |
| `0x622ED40` | `hook_OpenParachute` | No parachute |
| `0x4F21120` | `hook_get_AimingTime` | Fast scope |
| `0x4F62258` | `hook_OpenAim` | Fast scope |
| `0x4F630D8` | `hook_CloseAim` | Fast scope |
| `0x4F99294` | `hook_get_IsAiming` | Fast scope |
| `0x4F94018` | `newaim1` | Aim assist |
| `0x6B80F64` | `newaim2` | Aim assist |
| `0xB8DFF08` | `hook_IsTutorialEnabled` | Skip tutorial |
| `0x67EC37C` | `hook_get_AdvanceUAVEnabled` | Advance UAV |
| `0xC7C6430` | `hook_GetScaleRecoil` | No recoil |
| `0xBE00A6C` | `hook_GetPunchAngle` | No recoil |
| `0xBDF8BD0` | `hook_get_ChangeClipTime` | No reload |
| `0xBDF8DF8` | `hook_get_ChangeClipStartTime` | No reload |
| `0xBDF9000` | `hook_get_ChangeClipEndTime` | No reload |
| `0xC7C4A98` | `hook_GetRealSpreadModifier` | No spread |
| `0xBE00AB0` | `hook_GetShotSpread` | No spread |
| `0x6B5DEF4` | `hook_UpdateCameraShake` | No shake |
| `0xBE00C38` | `hook_SingleLineCheckPhysics` | Extend hitbox |

## libunity function offsets with names (CLASS.h, `FastOffsets`)

| Offset | Symbol |
|---|---|
| `0x4E55F88` | Camera_get_main |
| `0x4E55ACC` | Camera_WorldToScreenPoint |
| `0x4E5B18C` | Component_get_transform |
| `0x4EAFFD8` | Transform_get_position |
| `0xC47D6CC` | Gameplay_get_MatchGame |
| `0xC47E5C4` | Gameplay_get_LocalPawn |
| `0x4FDA3D4` | Pawn_get_IsFiring |
| `0x4FCEDB4` | Pawn_IsAiming |
| `0x4FEA184` | Pawn_get_LastPawnPos |
| `0x4FE9B40` | Pawn_get_HeadPosition |
| `0x4FEA030` | Pawn_get_PlayerName |
| `0x4FE9E48` | Pawn_get_TeamSeatId |
| `0x4E8B19C` | Input_GetTouch |
| `0x4E8B284` | Input_get_touchSupported |
| `0x4E8B18C` | Input_get_touchCount |
| `0x4E8AB44` | Input_get_mousePosition |
| `0x4E83A48` | Screen_get_width |
| `0x4E83AAC` | Screen_get_height |
| `0x4EBBB50` | Screen_get_dpi |
| `0x4FE577C` | Pawn_get_AimRotation |
| `0x4FE5844` | Pawn_set_AimRotation |
| `0x4ED0AEC` | Transform_get_forward |

## Class field offsets (CLASS.h)

| Constant | Offset | Meaning |
|---|---|---|
| `Class_Pawn_m_IsBot_Offset` | `0x5B9` | Pawn.m_IsBot |
| `Class_Pawn_m_IsAlive_Offset` | `0x548` | Pawn.m_IsAlive |
| `Class_Pawn_m_Mesh_Offset` | `0x628` | Pawn.m_Mesh |
| `Class_Pawn_m_HeadBone_Offset` | `0x308` | Pawn.m_HeadBone |
| `Class_AttackableTarget__m_AttackableInfo_Offset` | `0x78` | AttackableTarget.m_AttackableInfo |
| `Class_AttackableTarget__m_Health_Offset` | `0x34` | AttackableTarget.m_Health |
| `Class_AttackableTarget__m_MaxHealth_Offset` | `0x38` | AttackableTarget.m_MaxHealth |
| `Class_BaseGame__m_AllVehicles_Offset` | `0x1A0` | BaseGame.m_AllVehicles |
| `Class_BaseGame_EnemyPawns_Offset` | `0x178` | BaseGame.EnemyPawns |
| `Class_Pawn_m_LastFireWeaponName_Offset` | `0x570` | Pawn.m_LastFireWeaponName |
| `Class_Pawn_LastCanSeeState_Offset` | `0x980` | Pawn.LastCanSeeState |
| `Class_AttackableTarget_PlayerState_Offset` | `0x404` | AttackableTarget.PlayerState |
| `Class_Pawn_m_PlayerInfo_Offset` | `0x5C0` | Pawn.m_PlayerInfo |
| `Class_PlayerInfo_m_VestValue_Offset` | `0x5E8` | PlayerInfo.m_VestValue (armor) |
| `Class_PlayerInfo_m_VestMaxValue_Offset` | `0x5EC` | PlayerInfo.m_VestMaxValue |

## Notes

- `DOS(offset)` wraps offsets in oxorany string obfuscation (`tools/enc/oxorany.h`); the values above are the plaintext source values.
- `GET_OFF` parses them as hex at runtime; `BYPASS`/`PATCH`/`DOSHOOK` are defined at the top of hooks.h.
- `hooking()` resolves `libanogs.so` and `libunity.so` bases via `getAbsoluteAddress(...)` and installs everything with ShadowHook (`shadowhook_hook_func_addr`).
