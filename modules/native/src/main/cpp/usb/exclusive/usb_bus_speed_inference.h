#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

namespace neri::usb {

// 标准 GET_DESCRIPTOR(DEVICE_QUALIFIER) 的探测结果
enum class UsbDeviceQualifierProbe {
    NotQueried,
    Present,
    RequestError,
    Failed
};

// 一个接口备用设置里的等时端点
struct UsbIsochronousEndpointFacts {
    uint8_t address = 0;
    uint8_t attributes = 0;
    uint16_t maxPacketSize = 0;
    // UAC1 输出端点用 bSynchAddress 指向它的反馈端点
    uint8_t synchAddress = 0;
};

using UsbAltSettingEndpoints = std::vector<UsbIsochronousEndpointFacts>;

// 一个配置里与总线速度绑定的端点特征
struct UsbConfigurationSpeedTraits {
    bool known = false;
    bool highBandwidthIsochronousEndpoint = false;
    // 显式反馈端点里最小的负载字节数，没有反馈端点时为 0
    int smallestFeedbackPayloadBytes = 0;
};

struct UsbBusSpeedEvidence {
    // libusb_get_device_speed 的结果
    int reportedSpeed = 0;
    uint16_t bcdUsb = 0;
    // 设备描述符的 bMaxPacketSize0，0 表示没读到
    uint8_t controlPacketSize = 0;
    // usbfs 缓存的是按当前速度读出的配置描述符
    UsbConfigurationSpeedTraits activeConfiguration;
    UsbDeviceQualifierProbe deviceQualifier = UsbDeviceQualifierProbe::NotQueried;
    // DEVICE_QUALIFIER 和 OTHER_SPEED_CONFIGURATION 描述的都是“另一种速度”
    uint8_t otherSpeedControlPacketSize = 0;
    UsbConfigurationSpeedTraits otherSpeedConfiguration;
};

struct UsbBusSpeedResolution {
    int speed = 0;
    const char* source = "unknown";
};

// 一次枚举内的设备身份：重新插拔后内核会分配新的设备地址
struct UsbEnumerationIdentity {
    uint8_t busNumber = 0;
    uint8_t deviceAddress = 0;
    uint16_t vendorId = 0;
    uint16_t productId = 0;

    [[nodiscard]] bool valid() const { return busNumber != 0 || deviceAddress != 0; }
    [[nodiscard]] bool operator==(const UsbEnumerationIdentity& other) const {
        return busNumber == other.busNumber && deviceAddress == other.deviceAddress &&
            vendorId == other.vendorId && productId == other.productId;
    }
};

// 逐个格式重试会对同一台设备反复 nativeOpen，协商速度在一次枚举内不变，
// 描述符探测（不应答的设备每次要等 1 s 超时）只做一次。调用方自行加锁
class UsbBusSpeedProbeCache {
public:
    // 没有结论的结果可能只是一次偶发超时，过了这段时间允许重新探测
    static constexpr int64_t kUnresolvedReuseMicros = 30'000'000;

    [[nodiscard]] bool lookup(
        const UsbEnumerationIdentity& identity,
        int64_t nowMicros,
        UsbBusSpeedResolution* resolution
    ) const;
    void store(
        const UsbEnumerationIdentity& identity,
        int64_t nowMicros,
        const UsbBusSpeedResolution& resolution
    );

private:
    bool filled_ = false;
    UsbEnumerationIdentity identity_;
    UsbBusSpeedResolution resolution_;
    int64_t storedAtMicros_ = 0;
};

// 旧内核没有 USBDEVFS_GET_SPEED，包装文件描述符后 libusb 只能给出 UNKNOWN
[[nodiscard]] bool isUsbBusSpeedUnknown(int reportedSpeed);

// 附加事务位或超过 1023 字节的等时负载只在高速及以上总线存在
[[nodiscard]] bool isHighBandwidthIsochronousPacketSize(uint16_t wMaxPacketSize);

[[nodiscard]] UsbConfigurationSpeedTraits summarizeConfigurationSpeedTraits(
    const std::vector<UsbAltSettingEndpoints>& altSettings
);

// 解析原始配置描述符（OTHER_SPEED_CONFIGURATION 的返回值），按备用设置分组取出等时端点
[[nodiscard]] std::vector<UsbAltSettingEndpoints> parseConfigurationIsochronousEndpoints(
    const uint8_t* data,
    size_t length
);

// 只有设备描述符版本在 2.x 且没有更直接的证据时才需要发 DEVICE_QUALIFIER 请求
[[nodiscard]] bool shouldProbeDeviceQualifier(const UsbBusSpeedEvidence& evidence);

// 设备支持高速但当前速度还看不出来时，才去读另一种速度的配置做对比
[[nodiscard]] bool shouldProbeOtherSpeedConfiguration(const UsbBusSpeedEvidence& evidence);

// libusb 报告未知速度时按描述符推断：等时时序按 1 ms 帧还是 125 µs 微帧，
// 推断不出时保留 UNKNOWN，沿用原有的全速假设
[[nodiscard]] UsbBusSpeedResolution resolveUsbBusSpeed(const UsbBusSpeedEvidence& evidence);

} // namespace neri::usb
