package cn.byfragments.resume.account;

import java.util.List;

record UserPage(List<User> items, long total) {}
