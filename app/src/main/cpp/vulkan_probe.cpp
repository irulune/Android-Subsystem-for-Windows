// Reads the properties of the first Vulkan physical device so WinDroid can judge which
// graphics translation layers are realistic on this phone. Output is "key=value" lines.
#include <jni.h>
#include <vulkan/vulkan.h>

#include <string>
#include <vector>

namespace {

std::string versionString(uint32_t v) {
    return std::to_string(VK_VERSION_MAJOR(v)) + "." + std::to_string(VK_VERSION_MINOR(v)) + "." +
           std::to_string(VK_VERSION_PATCH(v));
}

void describe(VkPhysicalDevice device, std::vector<std::string>& lines) {
    VkPhysicalDeviceProperties properties{};
    vkGetPhysicalDeviceProperties(device, &properties);
    VkPhysicalDeviceFeatures features{};
    vkGetPhysicalDeviceFeatures(device, &features);

    lines.push_back("deviceName=" + std::string(properties.deviceName));
    lines.push_back("apiVersion=" + versionString(properties.apiVersion));
    lines.push_back("driverVersion=" + std::to_string(properties.driverVersion));
    lines.push_back("vendorId=" + std::to_string(properties.vendorID));
    lines.push_back("textureCompressionBC=" + std::to_string(features.textureCompressionBC));
    lines.push_back("geometryShader=" + std::to_string(features.geometryShader));

    uint32_t count = 0;
    vkEnumerateDeviceExtensionProperties(device, nullptr, &count, nullptr);
    std::vector<VkExtensionProperties> extensions(count);
    vkEnumerateDeviceExtensionProperties(device, nullptr, &count, extensions.data());
    for (const auto& extension : extensions) {
        lines.push_back("ext=" + std::string(extension.extensionName));
    }
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_io_github_irulune_windroid_hardware_VulkanProbe_nativeProbe(JNIEnv* env, jobject /* thiz */) {
    VkApplicationInfo application{};
    application.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    application.pApplicationName = "WinDroid probe";
    application.apiVersion = VK_API_VERSION_1_0;

    VkInstanceCreateInfo createInfo{};
    createInfo.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    createInfo.pApplicationInfo = &application;

    VkInstance instance = VK_NULL_HANDLE;
    if (vkCreateInstance(&createInfo, nullptr, &instance) != VK_SUCCESS) return nullptr;

    std::vector<std::string> lines;
    uint32_t count = 0;
    vkEnumeratePhysicalDevices(instance, &count, nullptr);
    if (count > 0) {
        std::vector<VkPhysicalDevice> devices(count);
        vkEnumeratePhysicalDevices(instance, &count, devices.data());
        describe(devices[0], lines);
    }
    vkDestroyInstance(instance, nullptr);
    if (lines.empty()) return nullptr;

    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(lines.size()), stringClass, nullptr);
    for (size_t i = 0; i < lines.size(); ++i) {
        jstring line = env->NewStringUTF(lines[i].c_str());
        env->SetObjectArrayElement(result, static_cast<jsize>(i), line);
        env->DeleteLocalRef(line);
    }
    return result;
}
