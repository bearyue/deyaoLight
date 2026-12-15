# Home Assistant 局域网网关（首版）

用插电的 Android 6.0 及以上手机运行 AquaLight，手机与 Home Assistant 在可互访的可信局域网中。HTTP 使用明文令牌，仅供可信局域网；不要做公网端口映射。建议给手机设置 DHCP 固定地址。

## 安装与开启

1. 安装 `AquaLight-debug.apk`；允许安装未知来源应用。启动后授权附近设备/蓝牙（旧系统需要定位权限和打开定位服务；Android 10/11 的锁屏网关扫描还需将定位权限设为始终允许），打开蓝牙并连接目标 `LBY003`。调试包能否覆盖已安装版本取决于签名是否一致；不一致时需先处理原安装包的数据。
2. 「更多」→「HA 网关模式」→「选择当前连接的 LBY003」，再进入网关设置，复制随机令牌并选择「开启网关」。允许通知，确认出现可停止的常驻通知。锁屏即可，不需要亮屏。
3. 固定手机 Wi-Fi 地址，保持插电，系统中将 AquaLight 设为不受电池优化限制，检查厂商后台管理和锁屏 Wi-Fi 设置。不同系统仍可能中止服务或限制网络，必须实测。手机重启或进程被系统结束后，首版须手动开启网关。
4. 网关运行期间手动控制暂停；从网关设置或通知停止网关后，可重新扫描手动控制。网关启动后主动连接选定的灯，保持蓝牙订阅，HA 和桌面共用连接。断线自动退避重连，已发送指令不会重放。需要用其他客户端时先停止网关释放蓝牙。

接口：`POST http://手机IP:8765/lamp/on` 开灯，`POST http://手机IP:8765/lamp/off` 关灯；请求头 `Authorization: Bearer <令牌>`。成功为 HTTP 200；鉴权失败 401，正忙 409，连接或写入失败 502，超时 504。每次交易最多约 20 秒，收到本次指令之后的新 `3202` 且电源位与目标一致（开灯为 `01`，关灯为 `00`） 才返回 200。不会发送校时或定时命令，不提供任意 BLE 写入接口。请求不会排队重放。

**电源位不等于可见发光**：现有设备记录中曾有电源位为 01 但灯未亮的情况，定时可能影响发光；需亲眼验收，不能仅凭 HTTP 200 判断。网关只确认状态位，不改定时。

## Home Assistant Core 2024.12.4 示例

将下面内容合并到现有 `configuration.yaml` 的 `rest_command:` 下（若已有该键，不要重复创建）：

```yaml
rest_command:
  aqualight_on:
    url: "http://手机IP:8765/lamp/on"
    method: POST
    headers:
      Authorization: !secret aqualight_authorization
    timeout: 30
  aqualight_off:
    url: "http://手机IP:8765/lamp/off"
    method: POST
    headers:
      Authorization: !secret aqualight_authorization
    timeout: 30
```

在 HA 的 `secrets.yaml` 中填写从手机复制的令牌，保留 `Bearer ` 前缀：

```yaml
aqualight_authorization: "Bearer 手机网关生成的令牌"
```

检查配置并重载 REST 命令或重启 HA。先在开发者工具 → 动作中手动调用 `rest_command.aqualight_on`，查看返回状态并观察灯；可用支持响应数据的调用查看 `status`。HA 2024.12.4 不会因为 HTTP 4xx/5xx 自动把动作变成异常，应检查响应及日志。确认手机能访问、令牌正确后，再看开发者工具中的房间灯实体：真实操作墙壁开关，确认实体确实从 `off` 变为 `on`；如果实体没有状态变化，自动化不会触发。

确认上述步骤后，再添加自动化。示例全天有效，房间灯开关分别对应水草灯开关。

```yaml
- alias: 房间灯开启时打开水草灯
  id: room_light_turns_on_aqualight
  mode: single
  trigger:
    - platform: state
      entity_id: light.房间灯实体占位符
      from: "off"
      to: "on"
  action:
    - service: rest_command.aqualight_on
      response_variable: gateway_response
    - if:
        - condition: template
          value_template: "{{ gateway_response.status != 200 }}"
      then:
        - service: system_log.write
          data:
            level: warning
            message: "AquaLight 网关开灯失败，HTTP {{ gateway_response.status }}"
```

```yaml
- alias: 房间灯关闭时关闭水草灯
  id: room_light_turns_off_aqualight
  mode: single
  trigger:
    - platform: state
      entity_id: light.房间灯实体占位符
      from: "on"
      to: "off"
  action:
    - service: rest_command.aqualight_off
      response_variable: gateway_response
    - if:
        - condition: template
          value_template: "{{ gateway_response.status != 200 }}"
      then:
        - service: system_log.write
          data:
            level: warning
            message: "AquaLight 网关关灯失败，HTTP {{ gateway_response.status }}"
```

将示例中的实体替换为 HA 中实际的合法实体 ID。网络断开等异常会显示在 HA 日志中；不要配置自动重试补发旧请求。

## 真机验收

- 分别记录网关开灯前后 `3202` 中的开/关定时时间，确认一致；观察灯实际亮起。
- 空闲时使用原小程序重新连接；灯不可达时不能返回 200，恢复后下一次请求可成功。
- 手机插电、锁屏过夜后，通过 HA 再发请求并观察灯。若失败，检查手机前台通知、Wi-Fi、厂商省电设置和 HA 日志。

这些项目需要实际手机、灯和 HA 环境验证；构建成功本身不代表上述验收已通过。
